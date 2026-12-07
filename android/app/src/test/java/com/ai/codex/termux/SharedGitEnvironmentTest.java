package com.ai.codex.termux;

import static org.junit.Assert.*;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class SharedGitEnvironmentTest {
    @Test public void trustsOnlyCanonicalProjectTreeAndPreservesExistingEntries() {
        Map<String, String> env = new HashMap<>();
        env.put("GIT_CONFIG_COUNT", "1");
        env.put("GIT_CONFIG_KEY_0", "core.quotepath");
        env.put("GIT_CONFIG_VALUE_0", "false");
        SharedGitEnvironment.addProjectTree(env, "/storage/emulated/0/codex/Projects");
        assertEquals("3", env.get("GIT_CONFIG_COUNT"));
        assertEquals("false", env.get("GIT_CONFIG_VALUE_0"));
        assertEquals("safe.directory", env.get("GIT_CONFIG_KEY_1"));
        assertEquals("/storage/emulated/0/codex/Projects", env.get("GIT_CONFIG_VALUE_1"));
        assertEquals("/storage/emulated/0/codex/Projects/*", env.get("GIT_CONFIG_VALUE_2"));
        assertFalse(env.containsValue("*"));
    }
    @Test public void refusesBroadRelativeOrUnnormalizedRoots() {
        for (String root : new String[]{"/", "relative", "/storage/*", "/storage/../", "/storage/line\nbreak"}) {
            try { SharedGitEnvironment.addProjectTree(new HashMap<>(), root); fail(root); }
            catch (IllegalArgumentException expected) {}
        }
    }
}
