package com.agy.gateway.handlers;

import android.content.Context;
import android.util.Log;

import com.agy.BuildConfig;
import com.agy.log.CommandHistory;
import com.agy.log.CommandRecord;
import com.agy.log.LogRingBuffer;
import com.agy.root.DangerousCommand;
import com.agy.root.RootConfirm;
import com.agy.root.RootPrefs;
import com.agy.root.RootProbe;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Handles command execution requests with detailed telemetry, outputs, and exit codes.
 */
public final class ExecHandler {

    private static final String TAG = "ExecHandler";
    /** Per-stream output cap: unbounded command output used to OOM the process. */
    private static final int MAX_OUTPUT_CHARS = 1024 * 1024;
    /** Callers may not request a longer run than this. */
    private static final long MAX_TIMEOUT_MS = 10 * 60 * 1000L;
    private static final long DEFAULT_TIMEOUT_MS = 30000L;
    private final Context context;
    private final CommandHistory history;
    private final LogRingBuffer logBuffer;

    public ExecHandler(Context context, CommandHistory history, LogRingBuffer logBuffer) {
        this.context = context.getApplicationContext();
        this.history = history;
        this.logBuffer = logBuffer;
    }

    public JSONObject handle(JSONObject payload) {
        String cmd = payload.optString("cmd", "").trim();
        String source = payload.optString("source", "agent");
        long timeoutMs = payload.optLong("timeout_ms", DEFAULT_TIMEOUT_MS);
        if (timeoutMs <= 0) {
            timeoutMs = DEFAULT_TIMEOUT_MS;
        } else if (timeoutMs > MAX_TIMEOUT_MS) {
            timeoutMs = MAX_TIMEOUT_MS;
        }
        boolean useRish = payload.optBoolean("rish", false);
        // Root mode (user toggle, default off) applies to plain exec calls;
        // an explicit rish request keeps the Shizuku shell channel.
        boolean useRoot = !useRish && RootPrefs.isRootMode(context);
        String identity = useRish ? "rish" : (useRoot ? "root" : "app");
        String cwdPath = payload.optString("cwd", context.getFilesDir().getAbsolutePath());

        String cmdId = "cmd_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 4);
        long startTime = System.currentTimeMillis();

        if (cmd.isEmpty()) {
            JSONObject err = new JSONObject();
            try {
                err.put("ok", false);
                err.put("error", "empty command");
            } catch (Exception ignored) {}
            return err;
        }

        if (BuildConfig.DEBUG) {
            String startMsg = String.format("[EXEC] START [%s] (source=%s): %s", cmdId, source, cmd);
            Log.d(TAG, startMsg);
            if (logBuffer != null) {
                logBuffer.append("exec", "DEBUG", startMsg);
            }
        }

        int exitCode = -1;
        StringBuilder stdoutBuf = new StringBuilder();
        StringBuilder stderrBuf = new StringBuilder();
        String status = "ERROR";
        String rejectReason = null;

        // Dangerous root commands need explicit user confirmation first.
        // This blocks the gateway worker thread for at most 60 seconds;
        // other connections run on their own pooled threads.
        if (useRoot) {
            String danger = DangerousCommand.classify(cmd, context.getPackageName());
            if (danger != null) {
                int decision = RootConfirm.request(context, cmd, danger);
                if (decision != RootConfirm.ALLOWED) {
                    status = "REJECTED";
                    rejectReason = decision == RootConfirm.TIMED_OUT
                            ? "危险命令确认超时（60 秒），已拒绝执行：" + danger
                            : "用户拒绝执行危险命令：" + danger;
                    stderrBuf.append(rejectReason);
                    long durationMs = System.currentTimeMillis() - startTime;
                    CommandRecord rejected = new CommandRecord(
                            cmdId, startTime, cmd, -1, durationMs,
                            "", rejectReason, status, source, identity);
                    history.record(rejected);
                    JSONObject resp = rejected.toJson();
                    try {
                        resp.put("ok", false);
                        resp.put("rejected", true);
                        resp.put("reject_reason", rejectReason);
                    } catch (Exception ignored) {}
                    return resp;
                }
            }
        }

        try {
            ProcessBuilder pb;
            if (useRish) {
                pb = new ProcessBuilder(resolveRishPath(), "-c", cmd);
            } else if (useRoot) {
                pb = new ProcessBuilder("su", "-c", cmd);
            } else {
                pb = new ProcessBuilder("/system/bin/sh", "-c", cmd);
            }

            File cwd = new File(cwdPath);
            if (cwd.isDirectory()) {
                pb.directory(cwd);
            }

            String home = context.getFilesDir().getAbsolutePath();
            pb.environment().put("HOME", home);
            pb.environment().put("PATH", home + "/usr/bin:" + home + "/runtime/bin:/system/bin:" + System.getenv("PATH"));
            pb.environment().put("RISH_APPLICATION_ID", context.getPackageName());
            pb.environment().remove("LD_LIBRARY_PATH");

            Process proc = pb.start();

            // Read stdout and stderr in background threads to avoid buffer deadlocks
            Thread outThread = new Thread(() -> drainStream(proc.getInputStream(), stdoutBuf), "StdoutDrain");
            Thread errThread = new Thread(() -> drainStream(proc.getErrorStream(), stderrBuf), "StderrDrain");
            outThread.start();
            errThread.start();

            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (finished) {
                exitCode = proc.exitValue();
                outThread.join(500);
                errThread.join(500);
                status = (exitCode == 0) ? "SUCCESS" : "FAILED";
            } else {
                proc.destroy();
                if (!proc.waitFor(2000, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly();
                }
                outThread.interrupt();
                errThread.interrupt();
                status = "TIMEOUT";
                stderrBuf.append("\n[Process timed out after ").append(timeoutMs).append("ms]");
            }
        } catch (Exception e) {
            status = "ERROR";
            stderrBuf.append("\nExecution exception: ").append(e.getMessage());
            Log.w(TAG, "exec error: " + e.getMessage());
            if (useRoot && e instanceof java.io.IOException) {
                // su vanished or stopped being executable: refresh the
                // cached probe state so settings/config stop claiming root.
                RootPrefs.saveProbe(context, RootProbe.suBinaryExists()
                        ? RootProbe.DENIED : RootProbe.NO_SU);
                stderrBuf.append("\nRoot 不可用：su 执行失败，请在 Root 设置中重新探测");
            }
        }

        long durationMs = System.currentTimeMillis() - startTime;
        String stdoutStr = stdoutBuf.toString().trim();
        String stderrStr = stderrBuf.toString().trim();

        CommandRecord record = new CommandRecord(cmdId, startTime, cmd, exitCode, durationMs, stdoutStr, stderrStr, status, source, identity);
        if (history != null) {
            history.record(record);
        }

        if (BuildConfig.DEBUG) {
            String endMsg = String.format("[EXEC] DONE [%s] (exit=%d, %dms, status=%s)", cmdId, exitCode, durationMs, status);
            Log.d(TAG, endMsg);
            if (logBuffer != null) {
                logBuffer.append("exec", (exitCode == 0 ? "INFO" : "WARN"), endMsg);
                if (!stderrStr.isEmpty()) {
                    logBuffer.append("exec", "WARN", "[stderr] " + stderrStr);
                }
            }
        }

        JSONObject resp = record.toJson();
        try {
            resp.put("ok", "SUCCESS".equals(status));
        } catch (Exception ignored) {}
        return resp;
    }

    private static void drainStream(InputStream in, StringBuilder out) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            boolean truncated = false;
            while ((line = reader.readLine()) != null) {
                // Keep draining (a full pipe would block the child) but stop
                // buffering past the cap.
                if (truncated) {
                    continue;
                }
                if (out.length() + line.length() + 1 > MAX_OUTPUT_CHARS) {
                    out.append("\n[output truncated at ").append(MAX_OUTPUT_CHARS).append(" chars]");
                    truncated = true;
                    continue;
                }
                if (out.length() > 0) {
                    out.append("\n");
                }
                out.append(line);
            }
        } catch (Exception ignored) {}
    }

    private String resolveRishPath() {
        File files = context.getFilesDir();
        File[] candidates = new File[]{
                new File(files, "usr/bin/rish"),
                new File(files, "runtime/bin/rish"),
                new File(files, "bin/rish")
        };
        for (File candidate : candidates) {
            if (candidate.exists() && candidate.canExecute()) {
                return candidate.getAbsolutePath();
            }
        }
        for (File candidate : candidates) {
            if (candidate.exists()) {
                return candidate.getAbsolutePath();
            }
        }
        return new File(files, "usr/bin/rish").getAbsolutePath();
    }
}
