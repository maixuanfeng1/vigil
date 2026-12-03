"""Shared helpers for disposable-emulator UI smoke tests."""
from pathlib import Path
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET


def run_adb(*args, timeout=25, shell_only=False):
    """Run an adb command, safely shell-quoting remote shell arguments."""
    if shell_only:
        cmd = ['adb', 'shell', shlex.join(args)]
    else:
        if args and args[0] == 'shell' and len(args) > 1:
            args = ('shell', shlex.join(args[1:]))
        cmd = ['adb', *args]
    return subprocess.check_output(
        cmd,
        text=True,
        stderr=subprocess.STDOUT,
        timeout=timeout,
    ).strip()


def tap_node(adb_fn, node):
    """Tap the center of a parsed uiautomator XML node."""
    bounds = list(map(int, re.findall(r'\d+', node.get('bounds', ''))))
    assert len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1], node.attrib
    adb_fn('shell', 'input', 'tap', str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))


def wait_until(probe, description, timeout=30, interval=1, on_success=None, ignore_errors=()):
    """Poll probe until truthy or timeout expires."""
    deadline = time.monotonic() + timeout
    last_error = None
    while time.monotonic() < deadline:
        try:
            value = probe()
            if value:
                if on_success is not None:
                    on_success(description)
                return value
            last_error = None
        except ignore_errors as error:
            last_error = error
        time.sleep(interval)
    if last_error is not None:
        raise AssertionError(f'{description} timed out (last error: {last_error})')
    raise AssertionError(description + ' timed out')


def dump_ui_nodes(adb_fn, remote_path, local_artifact=None, retries=3, shell_prefix=True):
    """Dump and parse a fresh Android UI hierarchy XML, rejecting stale or error dumps."""
    last_error = None
    for attempt in range(retries):
        try:
            if shell_prefix:
                adb_fn('shell', 'rm', '-f', remote_path)
                dump_out = adb_fn('shell', 'uiautomator', 'dump', remote_path)
                xml_text = adb_fn('shell', 'cat', remote_path)
            else:
                adb_fn('rm', '-f', remote_path)
                dump_out = adb_fn('uiautomator', 'dump', remote_path)
                xml_text = adb_fn('cat', remote_path)
            if 'ERROR:' in dump_out or 'dumped to:' not in dump_out:
                raise RuntimeError(f'uiautomator dump failed: {dump_out!r}')
            if not xml_text.strip():
                raise RuntimeError('uiautomator dump produced empty XML')
            nodes = list(ET.fromstring(xml_text).iter('node'))
            if local_artifact is not None:
                artifact_path = Path(local_artifact)
                artifact_path.parent.mkdir(parents=True, exist_ok=True)
                artifact_path.write_text(xml_text)
            return nodes
        except (subprocess.SubprocessError, ET.ParseError, RuntimeError) as error:
            last_error = error
            if attempt + 1 < retries:
                time.sleep(1)
    raise last_error
