package com.ai.codex.shizukuexec;

import java.io.IOException;

/** A bounded preparation failure, not a running executor crash or proof of exit. */
public final class ProcessPopulationUnavailableException extends IOException {
    private final String reason, liveness;
    private final int runtimePid, targetPid, attempts;
    private final boolean listedByAndroid;

    ProcessPopulationUnavailableException(String reason, int runtimePid, int targetPid, int attempts,
            boolean listedByAndroid, String liveness, Throwable cause) {
        super("Android process identity could not be verified: reason=" + reason
                + " runtimePid=" + runtimePid + " targetPid=" + targetPid + " attempts=" + attempts
                + " listedByAndroid=" + listedByAndroid + " liveness=" + liveness
                + "; process visibility must be restored before retrying", cause);
        this.reason = reason;
        this.runtimePid = runtimePid;
        this.targetPid = targetPid;
        this.attempts = attempts;
        this.listedByAndroid = listedByAndroid;
        this.liveness = liveness;
    }

    public String reason() { return reason; }
    public int runtimePid() { return runtimePid; }
    public int targetPid() { return targetPid; }
    public int attempts() { return attempts; }
    public boolean listedByAndroid() { return listedByAndroid; }
    public String liveness() { return liveness; }
}
