package com.vigil.app;

import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class DiagnosticGrantTargetTest {
    @Test public void callerProfileIsDerivedFromActualUid() {
        assertEquals(0, DiagnosticGrantTarget.userForUid(10234));
        assertEquals(999, DiagnosticGrantTarget.userForUid(99910234));
    }
    @Test public void privilegedSandboxAndIsolatedCallersAreRejected() {
        for (int uid : new int[]{-1,0,1000,2000,9999,20000,99000,99902000}) {
            try { DiagnosticGrantTarget.userForUid(uid); fail("Accepted UID " + uid); }
            catch (SecurityException expected) { }
        }
    }
    @Test public void onlyTheExactPackageCanReceiveGrants() {
        DiagnosticGrantTarget.requireOwnPackage("package:"+BuildConfig.APPLICATION_ID+" uid:10234\n",10234);
        for (String output : new String[]{null,"","package:com.example.other uid:10234", "package:"+BuildConfig.APPLICATION_ID+".fake uid:10234", "prefixpackage:"+BuildConfig.APPLICATION_ID+" uid:10234", "package:"+BuildConfig.APPLICATION_ID+" uid:10235", "package:"+BuildConfig.APPLICATION_ID}) {
            try { DiagnosticGrantTarget.requireOwnPackage(output,10234); fail("Accepted unrelated package/UID"); }
            catch (SecurityException expected) { }
        }
    }
    @Test public void restrictedSettingsGrantTargetsOnlyAndroid13AndOwnPackage() {
        assertNull(DiagnosticGrantTarget.restrictedSettingsCommand("0", 24));
        assertNull(DiagnosticGrantTarget.restrictedSettingsCommand("0", 32));
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "0",
                        BuildConfig.APPLICATION_ID, "ACCESS_RESTRICTED_SETTINGS", "allow"},
                DiagnosticGrantTarget.restrictedSettingsCommand("0", 33));
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "999",
                        BuildConfig.APPLICATION_ID, "ACCESS_RESTRICTED_SETTINGS", "allow"},
                DiagnosticGrantTarget.restrictedSettingsCommand("999", 37));
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "0",
                        BuildConfig.APPLICATION_ID, "GET_USAGE_STATS", "allow"},
                DiagnosticGrantTarget.usageStatsCommand("0"));
    }
    @Test public void restrictedSettingsDeniedDetectionMatchesAndroid13ModesOnly() {
        assertEquals("android:access_restricted_settings", DiagnosticGrantTarget.RESTRICTED_SETTINGS_OPSTR);
        for (int mode : new int[]{0, 1, 2, 3}) {
            assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(24, mode));
            assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(32, mode));
        }
        assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(33, 0));
        assertTrue(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(33, 1));
        assertTrue(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(33, 2));
        assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(33, 3));
        assertTrue(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(37, 2));
    }
    @Test public void adbGrantCommandsMatchProfileAndAndroidVersion() {
        assertArrayEquals(
                new String[]{"/system/bin/pm", "grant", "--user", "0",
                        BuildConfig.APPLICATION_ID, DirectGmsAccess.DUMP},
                DiagnosticGrantTarget.grantPermissionCommand("0", DirectGmsAccess.DUMP));
        String pre13 = DiagnosticGrantTarget.adbGrantCommands(0, 32);
        assertEquals(
                "adb shell pm grant --user 0 " + BuildConfig.APPLICATION_ID + " android.permission.DUMP\n"
                        + "adb shell pm grant --user 0 " + BuildConfig.APPLICATION_ID + " android.permission.PACKAGE_USAGE_STATS\n"
                        + "adb shell cmd appops set --user 0 " + BuildConfig.APPLICATION_ID + " GET_USAGE_STATS allow",
                pre13);
        String api33 = DiagnosticGrantTarget.adbGrantCommands(999, 33);
        assertEquals(
                "adb shell pm grant --user 999 " + BuildConfig.APPLICATION_ID + " android.permission.DUMP\n"
                        + "adb shell pm grant --user 999 " + BuildConfig.APPLICATION_ID + " android.permission.PACKAGE_USAGE_STATS\n"
                        + "adb shell cmd appops set --user 999 " + BuildConfig.APPLICATION_ID + " ACCESS_RESTRICTED_SETTINGS allow\n"
                        + "adb shell cmd appops set --user 999 " + BuildConfig.APPLICATION_ID + " GET_USAGE_STATS allow",
                api33);
        try {
            DiagnosticGrantTarget.adbGrantCommands(-1, 37);
            fail("Accepted negative user ID");
        } catch (IllegalArgumentException expected) { }
    }
    @Test public void shizukuDownloadUrlFollowsLocaleScriptAndRegion() {
        String expectedEn = "https://shizuku.rikka.app/download/";
        String expectedZhHans = "https://shizuku.rikka.app/zh-hans/download/";
        String expectedZhHant = "https://shizuku.rikka.app/zh-hant/download/";
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(null));
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.US));
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.JAPAN));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.CHINESE));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hans")));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-SG")));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hans-TW")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.TRADITIONAL_CHINESE));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hant")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-HK")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-MO")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hant-CN")));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedEn));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedZhHans));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedZhHant));
    }
}
