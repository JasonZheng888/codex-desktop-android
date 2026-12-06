package com.ai.codex;

import java.nio.file.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UpgradeResourcesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String CLIENTS = "usr/local/lib/codex/desktops/";
    private static final String CURRENT = CLIENTS + "26.1123.101703-0123456789abcdef";
    private Path file(Path root, String name) throws Exception {
        Path target = root.resolve(name);
        Files.createDirectories(target.getParent());
        return Files.writeString(target, "important");
    }
    private void client(Path root, String name) throws Exception {
        for (String entry : new String[]{"ChatGPT", "resources/app.asar", "resources/codex"}) file(root, name + "/" + entry);
    }
    @Test public void retiresProgramsAndAbandonedPayloadsWithoutFollowingLinksOrDeletingUserData() throws Exception {
        Path files = temp.newFolder("files").toPath(), root = Files.createDirectories(files.resolve("stage/root"));
        client(root, CURRENT);
        client(root, "usr/lib/chatgpt");
        client(root, CLIENTS + "26.1110.100001-fedcba9876543210");
        Path work = file(files, "projects/user.txt");
        Path auth = file(root, "home/codex/.codex/auth.json");
        Path home = file(root, "home/codex/.profile");
        Path phone = file(files, "codex-tools/phone-bridge.json");
        Path unrelated = file(root, CLIENTS + "user-custom/keep");
        file(files, "native-runtime-v1/python/bin/python");
        file(files, "codex-tools/bin/old-launcher");
        file(files, ".codex-payload-update-old/root/payload");
        file(root, CLIENTS + ".incoming-old/root/incomplete");
        file(root, "usr/local/libexec/codex/codex-native");
        Files.createSymbolicLink(root.resolve(CLIENTS + ".incoming-link"), work.getParent());
        file(files, "native/libtalloc.so.2");
        UpgradeResources.Result result = UpgradeResources.clearAfterExit(files, root, "/" + CURRENT, true);
        assertEquals(0, result.failures());
        assertTrue(result.bytes() > 0);
        for (Path keep : new Path[]{work, auth, home, phone, unrelated, files.resolve("native/libtalloc.so.2"), root.resolve(CURRENT + "/ChatGPT")})
            assertEquals("important", Files.readString(keep));
        assertFalse(Files.exists(root.resolve("usr/lib/chatgpt")));
        assertFalse(Files.exists(files.resolve("native-runtime-v1")));
        assertFalse(Files.exists(root.resolve(CLIENTS + ".incoming-old")));
        assertEquals(0, UpgradeResources.clearAfterExit(files, root, "/" + CURRENT, true).entries());
    }
    @Test public void failedStartupNeverCleansAndBundledActiveDesktopSurvives() throws Exception {
        Path files = temp.newFolder("files").toPath(), root = Files.createDirectories(files.resolve("root"));
        client(root, "usr/lib/chatgpt");
        Path old = file(root, CLIENTS + "26.1110.100001-fedcba9876543210/old");
        assertEquals(0, UpgradeResources.clearAfterExit(files, root, null, false).entries());
        assertTrue(Files.exists(old));
        UpgradeResources.clearAfterExit(files, root, "/usr/lib/chatgpt", true);
        assertTrue(Files.exists(root.resolve("usr/lib/chatgpt/ChatGPT")));
        assertFalse(Files.exists(old));
    }
    @Test public void skipsSymlinkedParentsAndExplicitlyReferencedRuntime() throws Exception {
        Path files = temp.newFolder("files").toPath(), root = Files.createDirectories(files.resolve("root"));
        client(root, CURRENT);
        Path outside = temp.newFolder("outside").toPath();
        Path keep = file(outside, "codex-native");
        Files.createDirectories(root.resolve("usr/local"));
        Files.createSymbolicLink(root.resolve("usr/local/libexec"), outside);
        file(root, "home/codex/.codex/config.toml");
        Files.writeString(root.resolve("home/codex/.codex/config.toml"), "command = 'native-runtime-v1/python'");
        Path python = file(files, "native-runtime-v1/python");
        var result = UpgradeResources.clearAfterExit(files, root, "/" + CURRENT, true);
        assertFalse(result.skipped().isEmpty());
        assertTrue(Files.exists(python));
        assertEquals("important", Files.readString(keep));
    }
    @Test public void rejectsForeignGuestAndIncompleteActiveDesktop() throws Exception {
        Path files = temp.newFolder("files").toPath(), foreign = temp.newFolder("foreign").toPath();
        assertThrows(java.io.IOException.class, () -> UpgradeResources.clearAfterExit(files, foreign, "/usr/lib/chatgpt", true));
        Path root = Files.createDirectories(files.resolve("root"));
        Files.createDirectories(root.resolve("usr/lib/chatgpt"));
        assertThrows(java.io.IOException.class, () -> UpgradeResources.clearAfterExit(files, root, "/usr/lib/chatgpt", true));
    }
}
