package com.vigil.app;

/** A one-time grant can target only this package in its actual Binder caller's profile. */
final class DiagnosticGrantTarget {
    static final String RESTRICTED_SETTINGS_OP = "ACCESS_RESTRICTED_SETTINGS";
    static final String RESTRICTED_SETTINGS_OPSTR = "android:access_restricted_settings";
    static final String USAGE_STATS_OP = "GET_USAGE_STATS";
    private static final int APP_OP_MODE_IGNORED = 1;
    private static final int APP_OP_MODE_ERRORED = 2;

    static int userForUid(int uid) {
        int appId = uid % 100000;
        if (uid < 0 || appId < 10000 || appId > 19999) throw new SecurityException("Application caller required");
        return uid / 100000;
    }

    static void requireOwnPackage(String packages, int uid) {
        if (packages != null) for (String line : packages.split("\r?\n")) {
            if (line.trim().equals("package:" + BuildConfig.APPLICATION_ID + " uid:" + uid)) return;
        }
        throw new SecurityException("Caller does not own this application");
    }

    static String[] restrictedSettingsCommand(String user, int sdkInt) {
        if (sdkInt < 33) return null;
        return new String[]{"/system/bin/cmd", "appops", "set", "--user", user,
                BuildConfig.APPLICATION_ID, RESTRICTED_SETTINGS_OP, "allow"};
    }

    static String[] usageStatsCommand(String user) {
        return new String[]{"/system/bin/cmd", "appops", "set", "--user", user,
                BuildConfig.APPLICATION_ID, USAGE_STATS_OP, "allow"};
    }

    static boolean isRestrictedSettingsModeDenied(int sdkInt, int mode) {
        return sdkInt >= 33 && (mode == APP_OP_MODE_IGNORED || mode == APP_OP_MODE_ERRORED);
    }
    private DiagnosticGrantTarget() { }
}
