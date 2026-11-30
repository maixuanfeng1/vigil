import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import _smoke_common
import check_direct_access
import check_gms_connection
import gradle_retry


def make_nodes(*specs):
    return [ET.Element('node', spec) for spec in specs]


class SmokeRecoveryTests(unittest.TestCase):
    def setUp(self):
        self.addCleanup(check_direct_access.lines.clear)
        self.addCleanup(check_gms_connection.lines.clear)

    def test_dump_ui_nodes_rejects_stale_xml_when_dump_prints_error_with_exit_zero(self):
        calls = {'dump': 0, 'rm': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'rm'):
                calls['rm'] += 1
                return ''
            if args[:2] == ('shell', 'uiautomator'):
                calls['dump'] += 1
                if calls['dump'] == 1:
                    return 'ERROR: null root node returned by UiTestAutomationBridge.'
                return 'UI hierchary dumped to: /data/local/tmp/ui.xml'
            if args[:2] == ('shell', 'cat'):
                if calls['dump'] == 1:
                    # Simulate a stale file that would falsely pass if dump output were ignored.
                    return '<hierarchy><node package="com.google.android.gms" text="Server: Connected" /></hierarchy>'
                return '<hierarchy><node package="com.vigil.app" text="Fresh" /></hierarchy>'
            return ''

        with mock.patch.object(_smoke_common.time, 'sleep'):
            result = _smoke_common.dump_ui_nodes(fake_adb, '/data/local/tmp/ui.xml', retries=3)
        self.assertEqual(calls['rm'], 2)
        self.assertEqual(calls['dump'], 2)
        self.assertEqual(result[0].get('text'), 'Fresh')

    def test_direct_access_nodes_retries_and_raises_when_exhausted(self):
        calls = {'count': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'uiautomator'):
                calls['count'] += 1
                raise subprocess.CalledProcessError(1, 'adb', 'ERROR: could not get idle state.')
            return ''

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(_smoke_common.time, 'sleep'):
            with self.assertRaises(subprocess.CalledProcessError):
                check_direct_access.nodes(retries=3)
        self.assertEqual(calls['count'], 3)

    def test_direct_access_nodes_writes_artifact_after_retry_recovery(self):
        calls = {'dump': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'uiautomator'):
                calls['dump'] += 1
                if calls['dump'] == 1:
                    raise subprocess.CalledProcessError(1, 'adb', 'ERROR: could not get idle state.')
                return 'UI hierchary dumped to: /data/local/tmp/fcmguard-direct-ui.xml'
            if args[:2] == ('shell', 'cat'):
                if calls['dump'] == 2:
                    return '<broken'
                return '<hierarchy><node package="com.vigil.app" text="OK" /></hierarchy>'
            return ''

        with tempfile.TemporaryDirectory() as td:
            old_cwd = Path.cwd()
            try:
                os.chdir(td)
                with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
                     mock.patch.object(_smoke_common.time, 'sleep'):
                    result = check_direct_access.nodes(retries=3)
                self.assertTrue((Path(td) / 'artifacts/direct-access-ui.xml').is_file())
            finally:
                os.chdir(old_cwd)
        self.assertEqual(calls['dump'], 3)
        self.assertEqual(result[0].get('package'), 'com.vigil.app')

    def test_direct_access_compare_throttles_relaunch_and_preserves_live_tile_session(self):
        adb_calls = []

        def fake_adb(*args, **kwargs):
            adb_calls.append(args)
            return ''

        gms_missing = make_nodes({'package': 'com.android.launcher3', 'text': 'Home'})
        gms_ready = make_nodes({'package': 'com.google.android.gms', 'text': 'Server: Connected'})
        vigil_ready = make_nodes(
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/statusHeadline', 'text': 'FCM connection: Connected'},
            {'package': 'com.vigil.app', 'resource-id': 'com.vigil.app:id/evidenceText', 'text': 'Read source: app diagnostic permissions'},
        )
        qs_not_expanded = make_nodes({'package': 'com.vigil.app', 'text': 'Vigil'})
        qs_stale = make_nodes({'package': 'com.android.systemui', 'content-desc': 'FCM · Unknown'})
        qs_ready = make_nodes({'package': 'com.android.systemui', 'content-desc': 'FCM · Connected'})

        node_sequence = [
            gms_missing,      # t=0: throttled (<5s since launch)
            gms_missing,      # t=6: triggers relaunch
            gms_ready,        # GMS ready
            vigil_ready,      # main() -> ensure_connection_tab()
            vigil_ready,      # dashboard() -> OK
            qs_not_expanded,  # t=12: throttled (<5s since initial expand)
            qs_not_expanded,  # t=18: triggers expand-settings retry
            qs_stale,         # SystemUI visible, waiting for live update without collapse
            qs_ready,         # tile updated live -> OK
        ]
        clock = {'t': 0.0}

        def fake_sleep(seconds):
            clock['t'] += 6.0 if seconds >= 1 else seconds

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(check_direct_access, 'nodes', side_effect=node_sequence), \
             mock.patch.object(check_direct_access.time, 'monotonic', side_effect=lambda: clock['t']), \
             mock.patch.object(check_direct_access.time, 'sleep', side_effect=fake_sleep):
            check_direct_access.compare('Reboot check', 'Connected', timeout=120)

        gms_launches = [c for c in adb_calls if c == ('shell', 'am', 'start', '-W', '-n', 'com.google.android.gms/.gcm.GcmDiagnostics')]
        self.assertEqual(len(gms_launches), 2)
        expands = [c for c in adb_calls if c == ('shell', 'cmd', 'statusbar', 'expand-settings')]
        self.assertEqual(len(expands), 2)
        # Only collapse before GMS launches (2), main() (1), and after tile verification (1); never during tile polling.
        collapses = [c for c in adb_calls if c == ('shell', 'cmd', 'statusbar', 'collapse')]
        self.assertEqual(len(collapses), 4)

    def test_gms_connection_expect_recovers_from_helper_timeout_and_unknown_ui(self):
        launches = []
        helper_results = iter([
            subprocess.TimeoutExpired('adb', 20),
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
            'CONNECTED',
        ])
        ui_values = iter(['UNKNOWN', 'UNKNOWN', 'CONNECTED'])

        def fake_helper():
            val = next(helper_results)
            if isinstance(val, Exception):
                raise val
            return val

        with mock.patch.object(check_gms_connection, 'helper', side_effect=fake_helper), \
             mock.patch.object(check_gms_connection, 'diagnostic_ui', side_effect=lambda: next(ui_values)), \
             mock.patch.object(check_gms_connection, 'launch_diagnostics', side_effect=lambda: launches.append(1)), \
             mock.patch.object(check_gms_connection.time, 'sleep'):
            check_gms_connection.expect('Online', 'CONNECTED', timeout=90)

        self.assertEqual(len(launches), 1)

    def test_gms_connection_diagnostic_ui_handles_transient_adb_error(self):
        with mock.patch.object(check_gms_connection, 'adb', side_effect=subprocess.CalledProcessError(1, 'adb')):
            self.assertEqual(check_gms_connection.diagnostic_ui(), 'UNKNOWN')


class GradleRetryTests(unittest.TestCase):
    def test_retries_only_transient_dependency_errors(self):
        self.assertTrue(gradle_retry.is_transient_dependency_failure(
            "Could not GET 'https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.pom'.\n"
            "Received status code 429 from server: Too Many Requests\n"
            "Could not resolve com.google.code.gson:gson:2.11.0."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "Could not GET 'https://repo.maven.apache.org/maven2/missing.pom'.\n"
            "Received status code 404 from server: Not Found\n"
            "Could not resolve com.example:missing:1.0."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "> Task :app:testDebugUnitTest FAILED\n"
            "Could not GET 'https://example.test/fixture'\n"
            "Received status code 429 from server: Too Many Requests\n"
            "Caused by: org.gradle.api.tasks.VerificationException: There were failing tests."
        ))
        self.assertFalse(gradle_retry.is_transient_dependency_failure(
            "> Task :app:compileDebugJavaWithJavac FAILED\n"
            "error: cannot find symbol\n"
            "Could not resolve something; Read timed out"
        ))

    def test_run_gradle_retries_transient_429_and_never_retries_test_failure(self):
        class FakeProc:
            def __init__(self, lines, code):
                self.stdout = iter(lines)
                self._code = code

            def wait(self):
                return self._code

        transient_procs = iter([
            FakeProc([
                "Could not resolve com.google.code.gson:gson:2.11.0.\n",
                "Received status code 429 from server: Too Many Requests\n",
            ], 1),
            FakeProc(["BUILD SUCCESSFUL\n"], 0),
        ])
        with mock.patch.object(gradle_retry.subprocess, 'Popen', side_effect=lambda *a, **kw: next(transient_procs)), \
             mock.patch.object(gradle_retry.time, 'sleep') as sleep_mock:
            self.assertEqual(gradle_retry.run_gradle([':app:assembleDebug'], max_attempts=3, retry_delay=1), 0)
            sleep_mock.assert_called_once_with(1)

        test_fail_calls = {'n': 0}

        def make_test_fail(*a, **kw):
            test_fail_calls['n'] += 1
            return FakeProc([
                "> Task :app:testDebugUnitTest FAILED\n",
                "Could not GET 'https://example.test/x' Received status code 429\n",
            ], 1)

        with mock.patch.object(gradle_retry.subprocess, 'Popen', side_effect=make_test_fail), \
             mock.patch.object(gradle_retry.time, 'sleep') as sleep_mock:
            self.assertEqual(gradle_retry.run_gradle([':app:testDebugUnitTest'], max_attempts=3, retry_delay=1), 1)
            self.assertEqual(test_fail_calls['n'], 1)
            sleep_mock.assert_not_called()


if __name__ == '__main__':
    unittest.main()
