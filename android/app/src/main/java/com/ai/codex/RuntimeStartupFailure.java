package com.ai.codex;

import com.ai.codex.shizukuexec.ApplicationAdmissionException;
import com.ai.codex.shizukuexec.ProcessPopulationUnavailableException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Only verified preparation incompatibilities suspend automatic recovery. */
public final class RuntimeStartupFailure {
    private RuntimeStartupFailure() {}

    public static Throwable persistentCause(Throwable error) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = 0; error != null && i < 32 && seen.add(error); i++, error = error.getCause()) {
            if (error instanceof ProcessPopulationUnavailableException) return error;
            if (error instanceof ApplicationAdmissionException admission && admission.isPersistent()) return error;
        }
        return null;
    }

    public static String message(Throwable error) {
        Throwable cause = persistentCause(error);
        if (cause instanceof ProcessPopulationUnavailableException population) {
            return "无法核验 Android 进程信息（" + population.reason() + "）。\n"
                    + "已重新采集 " + population.attempts() + " 次，目标 PID=" + population.targetPid()
                    + "，存活检查=" + population.liveness() + "。\n"
                    + "自动恢复已暂停。请导出日志，检查进程隐藏或 /proc 访问限制后手动重试。";
        }
        if (cause instanceof ApplicationAdmissionException admission) {
            return "本地执行启动检查未通过（" + admission.reasonCode() + "）。\n"
                    + admission.observed() + "\n自动恢复已暂停，请导出日志并在处理原因后手动重试。";
        }
        throw new IllegalArgumentException("Not a persistent startup failure");
    }
}
