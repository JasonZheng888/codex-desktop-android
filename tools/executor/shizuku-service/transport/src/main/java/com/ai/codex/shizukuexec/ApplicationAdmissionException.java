package com.ai.codex.shizukuexec;

import java.io.IOException;

/** A pre-fork refusal with actual launching-thread observations, never commands. */
@androidx.annotation.Keep
public final class ApplicationAdmissionException extends IOException {
    private final String reasonCode, observed;
    private final int syscallErrno, nativeLine;

    // Called by the JNI launcher before fork. Keep this constructor for JNI.
    @androidx.annotation.Keep
    public ApplicationAdmissionException(String reasonCode, String observed, int syscallErrno, int nativeLine) {
        super("Application admission refused: " + checkedCode(reasonCode) + "; " + bounded(observed));
        this.reasonCode = checkedCode(reasonCode);
        this.observed = bounded(observed);
        this.syscallErrno = syscallErrno >= 1 && syscallErrno <= 4095 ? syscallErrno : 0;
        this.nativeLine = Math.max(0, Math.min(999999, nativeLine));
    }

    private static String checkedCode(String value) {
        return value != null && value.matches("[a-z_]{1,64}") ? value : "invalid_native_diagnostic";
    }
    private static String bounded(String value) {
        return AdmissionTrace.ascii(value, 1024);
    }
    public String reasonCode() { return reasonCode; }
    public String observed() { return observed; }
    public int syscallErrno() { return syscallErrno; }
    public int nativeLine() { return nativeLine; }
    /** Failed kernel observations can be resampled; a real mismatch will persist. */
    public boolean isPersistent() { return !reasonCode.endsWith("_unavailable"); }
}
