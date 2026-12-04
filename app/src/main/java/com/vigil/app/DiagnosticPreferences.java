package com.vigil.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** User preferences and rate limits; connection verdicts come only from automatic reads. */
final class DiagnosticPreferences {
    static final String QUICK_SETTINGS_TILE_ADDED = "quick_settings_tile_added";
    private static final String KEY_SELECTED = "selected";
    private static final Object SELECTED_LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("push_diagnostics_v3", Context.MODE_PRIVATE); }
    static boolean isQuickSettingsTileAdded(Context c) {
        return prefs(c).getBoolean(QUICK_SETTINGS_TILE_ADDED, false);
    }
    static void setQuickSettingsTileAdded(Context c, boolean added) {
        prefs(c).edit().putBoolean(QUICK_SETTINGS_TILE_ADDED, added).apply();
    }
    static Set<String> selected(Context c) {
        synchronized (SELECTED_LOCK) {
            return readSelectedLocked(c);
        }
    }
    /** Replaces the full watched set; production mutations should use setSelected/removeSelected. */
    static void selected(Context c, Set<String> packages) {
        synchronized (SELECTED_LOCK) {
            Set<String> copy = packages == null ? new HashSet<>() : new HashSet<>(packages);
            prefs(c).edit().putStringSet(KEY_SELECTED, copy).apply();
        }
    }
    static Set<String> setSelected(Context c, String packageName, boolean checked) {
        synchronized (SELECTED_LOCK) {
            Set<String> current = readSelectedLocked(c);
            if (packageName == null || packageName.isEmpty()) return current;
            boolean changed = checked ? current.add(packageName) : current.remove(packageName);
            if (changed) {
                prefs(c).edit().putStringSet(KEY_SELECTED, new HashSet<>(current)).apply();
            }
            return current;
        }
    }
    static Set<String> removeSelected(Context c, Collection<String> packagesToRemove) {
        synchronized (SELECTED_LOCK) {
            Set<String> current = readSelectedLocked(c);
            if (packagesToRemove == null || packagesToRemove.isEmpty()) return current;
            if (current.removeAll(packagesToRemove)) {
                prefs(c).edit().putStringSet(KEY_SELECTED, new HashSet<>(current)).apply();
            }
            return current;
        }
    }
    private static Set<String> readSelectedLocked(Context c) {
        Set<String> stored = prefs(c).getStringSet(KEY_SELECTED, Collections.emptySet());
        return stored == null ? new HashSet<>() : new HashSet<>(stored);
    }
    static boolean requestAllowed(Context c) {
        long now = SystemClock.elapsedRealtime();
        long previous = prefs(c).getLong("request_elapsed", -60000);
        if (previous <= now && now - previous < 60000) return false;
        prefs(c).edit().putLong("request_elapsed", now).apply();
        return true;
    }
}
