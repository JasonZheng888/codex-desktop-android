package com.ai.codex;

/** An APK/environment mismatch needs repair, not an automatic restart loop. */
public final class BackendInitializationException extends java.io.IOException {
    public BackendInitializationException(Throwable cause) {
        super("内嵌 Termux 后端准备失败：" + cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
    }
}
