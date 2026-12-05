package com.agy.root;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persists the Root execution mode toggle and the last root probe result.
 * Follows the existing small-prefs pattern (ThemePrefs / DesktopModePrefs)
 * on the shared "agy_prefs" file.
 */
public final class RootPrefs {

    private static final String PREFS = "agy_prefs";
    private static final String KEY_ROOT_MODE = "root_mode";
    private static final String KEY_PROBE_STATE = "root_probe_state";
    private static final String KEY_PROBE_AT = "root_probe_at";

    private RootPrefs() {
    }

    public static boolean isRootMode(Context context) {
        return prefs(context).getBoolean(KEY_ROOT_MODE, false);
    }

    public static void setRootMode(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_ROOT_MODE, enabled).apply();
    }

    /** Last probe outcome; see {@link RootProbe} state constants. */
    public static int probeState(Context context) {
        return prefs(context).getInt(KEY_PROBE_STATE, RootProbe.UNKNOWN);
    }

    public static long probeAtMillis(Context context) {
        return prefs(context).getLong(KEY_PROBE_AT, 0L);
    }

    public static void saveProbe(Context context, int state) {
        prefs(context).edit()
                .putInt(KEY_PROBE_STATE, state)
                .putLong(KEY_PROBE_AT, System.currentTimeMillis())
                .apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
