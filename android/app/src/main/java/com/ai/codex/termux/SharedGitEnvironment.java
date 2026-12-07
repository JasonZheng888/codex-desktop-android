package com.ai.codex.termux;

import java.nio.file.Path;
import java.util.Map;

/** Shared storage reports a synthetic owner. Trust only the chosen project tree. */
public final class SharedGitEnvironment {
    private SharedGitEnvironment() {}

    public static void addProjectTree(Map<String, String> env, String canonicalRoot) {
        Path root = Path.of(canonicalRoot);
        if (!root.isAbsolute() || root.getParent() == null || !root.normalize().equals(root)
                || canonicalRoot.indexOf('*') >= 0 || canonicalRoot.indexOf('\n') >= 0)
            throw new IllegalArgumentException("Git project root must be a specific absolute directory");
        int count = Integer.parseInt(env.getOrDefault("GIT_CONFIG_COUNT", "0"));
        if (count < 0 || count > 1022) throw new IllegalArgumentException("Invalid Git environment count");
        for (String scope : new String[]{root.toString(), root + "/*"}) {
            env.put("GIT_CONFIG_KEY_" + count, "safe.directory");
            env.put("GIT_CONFIG_VALUE_" + count, scope);
            count++;
        }
        env.put("GIT_CONFIG_COUNT", Integer.toString(count));
    }
}
