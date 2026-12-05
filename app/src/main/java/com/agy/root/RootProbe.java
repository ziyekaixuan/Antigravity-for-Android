package com.agy.root;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Detects whether this app can obtain root through {@code su}.
 *
 * Probing executes {@code su -c id}, which on Magisk devices raises the
 * authorization prompt. It must therefore only run on explicit user action
 * (turning the Root mode switch on, or tapping re-probe in settings) —
 * never unconditionally at app start. The result is cached in
 * {@link RootPrefs} so the rest of the app can read it without re-probing.
 */
public final class RootProbe {

    private static final String TAG = "RootProbe";

    public static final int UNKNOWN = 0;
    public static final int GRANTED = 1;
    public static final int DENIED = 2;
    public static final int NO_SU = 3;

    /** Magisk prompts can take a while; give the user time to tap Allow. */
    private static final long PROBE_TIMEOUT_MS = 20_000L;

    private static final String[] SU_PATHS = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/system/bin/.ext/.su",
    };

    private RootProbe() {
    }

    /** Cheap existence check; never executes anything, never prompts. */
    public static boolean suBinaryExists() {
        for (String path : SU_PATHS) {
            if (new File(path).exists()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs {@code su -c id} and classifies the outcome. Blocking: call off
     * the UI thread. Saves the result to {@link RootPrefs}.
     */
    public static int probe(Context context) {
        int state = runProbe();
        RootPrefs.saveProbe(context, state);
        return state;
    }

    private static int runProbe() {
        Process proc = null;
        try {
            proc = new ProcessBuilder("su", "-c", "id")
                    .redirectErrorStream(true)
                    .start();
        } catch (IOException e) {
            Log.w(TAG, "su not executable: " + e.getMessage());
            return NO_SU;
        }
        final Process p = proc;
        try {
            StringBuilder out = new StringBuilder();
            Thread drain = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (out) {
                            out.append(line).append('\n');
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "RootProbeDrain");
            drain.setDaemon(true);
            drain.start();

            boolean finished = proc.waitFor(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return DENIED;
            }
            drain.join(500);
            String text;
            synchronized (out) {
                text = out.toString();
            }
            if (proc.exitValue() == 0 && text.contains("uid=0")) {
                return GRANTED;
            }
            return DENIED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (proc != null) {
                proc.destroyForcibly();
            }
            return DENIED;
        }
    }

    /** Short machine-readable label for config JSON / bridge payloads. */
    public static String stateLabel(int state) {
        switch (state) {
            case GRANTED:
                return "granted";
            case DENIED:
                return "denied";
            case NO_SU:
                return "no_su";
            default:
                return "unknown";
        }
    }
}
