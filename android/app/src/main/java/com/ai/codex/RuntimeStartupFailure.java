package com.ai.codex;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Only verified preparation incompatibilities suspend automatic recovery. */
public final class RuntimeStartupFailure {
    private RuntimeStartupFailure() {}

    public static Throwable persistentCause(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; error != null && i < 32 && seen.add(error); i++, error = error.getCause()) {
            if (error instanceof BackendInitializationException) return error;
        }
        return null;
    }

    public static String message(Throwable error) {
        Throwable cause = persistentCause(error);
        if (cause instanceof BackendInitializationException) {
            return cause.getMessage() + "\n自动恢复已暂停，请导出日志并在修复后重试。";
        }
        throw new IllegalArgumentException("Not a persistent startup failure");
    }
}
