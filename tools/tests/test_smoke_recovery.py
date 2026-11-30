from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_direct_access
import check_gms_connection


def make_nodes(*specs):
    return [ET.Element('node', spec) for spec in specs]


class SmokeRecoveryTests(unittest.TestCase):
    def test_direct_access_nodes_retries_transient_uiautomator_and_parse_errors(self):
        calls = {'count': 0}

        def fake_adb(*args, **kwargs):
            if args[:2] == ('shell', 'uiautomator'):
                calls['count'] += 1
                if calls['count'] == 1:
                    raise subprocess.CalledProcessError(1, 'adb', 'ERROR: could not get idle state.')
                return 'UI hierchary dumped'
            if args[:2] == ('shell', 'cat'):
                if calls['count'] == 2:
                    return '<broken'
                return '<hierarchy><node package="com.vigil.app" text="OK" /></hierarchy>'
            return ''

        with tempfile.TemporaryDirectory() as td:
            old_cwd = Path.cwd()
            try:
                import os
                os.chdir(td)
                with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
                     mock.patch.object(check_direct_access.time, 'sleep'):
                    result = check_direct_access.nodes(retries=3)
            finally:
                os.chdir(old_cwd)
        self.assertEqual(calls['count'], 3)
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0].get('package'), 'com.vigil.app')

    def test_direct_access_compare_relaunches_gms_and_reopens_quick_settings(self):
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
            gms_missing,      # google poll 1 -> triggers relaunch
            gms_ready,        # google poll 2 -> OK
            vigil_ready,      # main() -> ensure_connection_tab()
            vigil_ready,      # dashboard() -> OK
            qs_not_expanded,  # tile poll 1 -> triggers expand-settings
            *[qs_stale] * 8,  # 8 stale polls -> triggers collapse + expand-settings
            qs_ready,         # tile poll -> OK
        ]

        with mock.patch.object(check_direct_access, 'adb', side_effect=fake_adb), \
             mock.patch.object(check_direct_access, 'nodes', side_effect=node_sequence), \
             mock.patch.object(check_direct_access.time, 'sleep'):
            check_direct_access.compare('Reboot check', 'Connected', timeout=120)

        gms_launches = [c for c in adb_calls if c == ('shell', 'am', 'start', '-W', '-n', 'com.google.android.gms/.gcm.GcmDiagnostics')]
        self.assertEqual(len(gms_launches), 2)
        expands = [c for c in adb_calls if c == ('shell', 'cmd', 'statusbar', 'expand-settings')]
        # Initial expand + retry when SystemUI absent + periodic collapse/re-expand refresh.
        self.assertEqual(len(expands), 3)

    def test_gms_connection_expect_relaunches_diagnostics_after_unknown_streak(self):
        launches = []
        ui_values = iter(['UNKNOWN', 'UNKNOWN', 'CONNECTED'])

        with mock.patch.object(check_gms_connection, 'helper', return_value='CONNECTED'), \
             mock.patch.object(check_gms_connection, 'diagnostic_ui', side_effect=lambda: next(ui_values)), \
             mock.patch.object(check_gms_connection, 'launch_diagnostics', side_effect=lambda: launches.append(1)), \
             mock.patch.object(check_gms_connection.time, 'sleep'):
            check_gms_connection.expect('Online', 'CONNECTED', timeout=90)

        self.assertEqual(len(launches), 1)

    def test_gms_connection_diagnostic_ui_handles_transient_adb_error(self):
        with mock.patch.object(check_gms_connection, 'adb', side_effect=subprocess.CalledProcessError(1, 'adb')):
            self.assertEqual(check_gms_connection.diagnostic_ui(), 'UNKNOWN')


if __name__ == '__main__':
    unittest.main()
