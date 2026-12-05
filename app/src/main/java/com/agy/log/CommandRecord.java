package com.agy.log;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Detailed telemetry record of an executed command and its full response.
 */
public final class CommandRecord {

    public final String id;
    public final long timestamp;
    public final String cmd;
    public final int exitCode;
    public final long durationMs;
    public final String stdout;
    public final String stderr;
    public final String status;
    public final String source;
    /** Execution identity: "app", "rish" (Shizuku shell), or "root". */
    public final String identity;

    public CommandRecord(String id, long timestamp, String cmd, int exitCode,
                         long durationMs, String stdout, String stderr, String status, String source) {
        this(id, timestamp, cmd, exitCode, durationMs, stdout, stderr, status, source, "app");
    }

    public CommandRecord(String id, long timestamp, String cmd, int exitCode,
                         long durationMs, String stdout, String stderr, String status, String source,
                         String identity) {
        this.id = id;
        this.timestamp = timestamp;
        this.cmd = cmd != null ? cmd : "";
        this.exitCode = exitCode;
        this.durationMs = durationMs;
        this.stdout = stdout != null ? stdout : "";
        this.stderr = stderr != null ? stderr : "";
        this.status = status != null ? status : "UNKNOWN";
        this.source = source != null ? source : "system";
        this.identity = identity != null ? identity : "app";
    }

    public JSONObject toJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("id", id);
            obj.put("time", timestamp);
            obj.put("cmd", cmd);
            obj.put("exit_code", exitCode);
            obj.put("duration_ms", durationMs);
            obj.put("stdout", LogRedactor.redact(stdout));
            obj.put("stderr", LogRedactor.redact(stderr));
            obj.put("status", status);
            obj.put("source", source);
            obj.put("identity", identity);
        } catch (JSONException ignored) {
        }
        return obj;
    }
}
