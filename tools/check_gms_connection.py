#!/usr/bin/env python3
"""Compare the real shell helper with actual Google Diagnostics on a disposable emulator."""
from pathlib import Path
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

from _smoke_common import dump_ui_nodes

lines = []


def adb(*args):
    return subprocess.check_output(['adb', 'shell', shlex.join(args)], text=True,
                                   stderr=subprocess.STDOUT, timeout=25).strip()


def launch_diagnostics():
    for command in (('wm', 'dismiss-keyguard'),
                    ('cmd', 'statusbar', 'collapse'),
                    ('am', 'start', '-W', '-n', 'com.google.android.gms/.gcm.GcmDiagnostics')):
        try:
            adb(*command)
        except subprocess.SubprocessError:
            pass


def helper():
    command = ('CLASSPATH=/data/local/tmp/fcmguard-app.apk:/data/local/tmp/fcmguard-test.apk '
               'app_process /system/bin com.vigil.app.ShellSettingsProbe connectionOnly')
    output = subprocess.check_output(['adb', 'shell', command], text=True, timeout=20)
    found = re.search(r'^GMS_CURRENT_STATE=(\w+)$', output, re.M)
    assert found, 'No helper result'
    return found.group(1)


def diagnostic_ui():
    try:
        nodes = dump_ui_nodes(
            adb,
            '/data/local/tmp/fcmguard-diagnostics-ui.xml',
            local_artifact=None,
            retries=1,
            shell_prefix=False,
        )
    except (subprocess.SubprocessError, ET.ParseError, RuntimeError):
        return 'UNKNOWN'
    for node in nodes:
        if node.get('package') != 'com.google.android.gms':
            continue
        found = re.match(r'^Server:\s*(Connected|Disconnected|Connecting|Not connected)\b', node.get('text', ''), re.I)
        if found:
            return 'CONNECTED' if found.group(1).lower() == 'connected' else 'DISCONNECTED'
    return 'UNKNOWN'


def safe_helper():
    try:
        return helper()
    except (subprocess.SubprocessError, AssertionError):
        return 'ERROR'


def expect(label, expected, timeout=90):
    deadline = time.monotonic() + timeout
    observations = set()
    unknown_streak = 0
    while time.monotonic() < deadline:
        before = safe_helper()
        ui = diagnostic_ui()
        after = safe_helper()
        observations.add((before, ui, after))
        if before == after == ui == expected:
            lines.append(f'{label}: helper={after}, Google Diagnostics={ui}: OK')
            print(lines[-1], flush=True)
            return
        if ui == 'UNKNOWN':
            unknown_streak += 1
            if unknown_streak >= 2:
                launch_diagnostics()
                unknown_streak = 0
        else:
            unknown_streak = 0
        time.sleep(2)
    raise AssertionError(f'{label}: expected {expected}, observed {sorted(observations)}')


def run():
    assert adb('getprop', 'ro.kernel.qemu') == '1', 'Use only on disposable emulator images'
    assert adb('getprop', 'ro.build.version.sdk') == '37', 'Expected Android 17'
    original = adb('settings', 'get', 'global', 'airplane_mode_on')
    try:
        adb('cmd', 'connectivity', 'airplane-mode', 'disable')
        launch_diagnostics()
        expect('Online', 'CONNECTED')
        adb('cmd', 'connectivity', 'airplane-mode', 'enable')
        expect('Airplane mode', 'DISCONNECTED')
        adb('cmd', 'connectivity', 'airplane-mode', 'disable')
        expect('Network restored', 'CONNECTED')
        lines.append('GMS_CONNECTION_VERIFIED: real GMS service matches actual Diagnostics in all three states')
        print(lines[-1], flush=True)
    finally:
        Path('artifacts').mkdir(exist_ok=True)
        Path('artifacts/gms-connection-smoke.log').write_text('\n'.join(lines) + '\n')
        try:
            adb('cmd', 'connectivity', 'airplane-mode', 'enable' if original == '1' else 'disable')
        except subprocess.SubprocessError:
            pass


if __name__ == '__main__':
    run()
