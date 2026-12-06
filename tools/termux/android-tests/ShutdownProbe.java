package com.ai.codex.termux;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import java.util.Set;

/** Run on Android with app_process; no APK installation, account or CLI needed. */
public final class ShutdownProbe {
    public static void main(String[] args) throws Exception {
        checkUpgradeCleanup();
        java.nio.file.Path profileHome = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("/data/local/tmp"), "codex-profile-probe-");
        java.nio.file.Path profile = profileHome.resolve(".profile");
        try {
            java.nio.file.Files.writeString(profile, "# codex:local-tools:v1 begin\nexport PATH=old:$PATH\n# codex:local-tools:v1 end\nuser\n");
            com.ai.codex.LegacyShellProfile.migrate(profileHome);
            if (!java.nio.file.Files.readString(profile).equals("user\n")) throw new AssertionError("Android profile migration failed");
        } finally {
            java.nio.file.Files.deleteIfExists(profile);
            java.nio.file.Files.delete(profileHome);
        }
        Thread watchdog = new Thread(() -> {
            try { Thread.sleep(3000); }
            catch (InterruptedException finished) { return; }
            System.err.println("FAIL: shutdown did not finish within 3 seconds");
            System.exit(3);
        }, "shutdown-probe-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
        TermuxCliBridge bridge = new TermuxCliBridge(null, error -> {
            throw new AssertionError("Normal shutdown reported a transport failure", error);
        });
        LocalSocket peer = null;
        if (args.length > 0 && args[0].equals("header")) {
            peer = new LocalSocket();
            peer.connect(new LocalSocketAddress(bridge.socketName, LocalSocketAddress.Namespace.ABSTRACT));
            var field = TermuxCliBridge.class.getDeclaredField("sockets");
            field.setAccessible(true);
            long deadline = System.nanoTime() + 1_000_000_000L;
            while (true) {
                synchronized (bridge) { if (((Set<?>)field.get(bridge)).size() == 1) break; }
                if (System.nanoTime() >= deadline) throw new AssertionError("Peer was not accepted");
                Thread.sleep(5);
            }
        }
        // Let accept/read enter their native blocking syscall before closing.
        Thread.sleep(100);
        long started = System.nanoTime();
        bridge.close();
        bridge.close(); // Shutdown remains idempotent.
        bridge.awaitStopped();
        if (peer != null) {
            peer.setSoTimeout(1000);
            if (peer.getInputStream().read() != -1) throw new AssertionError("Peer did not receive EOF");
            peer.close();
        }
        watchdog.interrupt();
        System.out.println("PASS " + (args.length > 0 ? args[0] : "idle") + " shutdownMs="
                + (System.nanoTime() - started) / 1_000_000);
        System.exit(0);
    }

    private static void checkUpgradeCleanup() throws Exception {
        var files = java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("/data/local/tmp"), "codex-cleanup-probe-");
        try {
            var root = files.resolve("root");
            for (String path : new String[]{"usr/lib/chatgpt/ChatGPT", "usr/lib/chatgpt/resources/app.asar",
                    "usr/lib/chatgpt/resources/codex", "home/codex/.codex/config.toml"}) {
                var target = root.resolve(path);
                java.nio.file.Files.createDirectories(target.getParent());
                java.nio.file.Files.writeString(target, "keep");
            }
            var project = files.resolve("projects/important.txt");
            java.nio.file.Files.createDirectories(project.getParent());
            java.nio.file.Files.writeString(project, "user project");
            var old = files.resolve("native-runtime-v1");
            java.nio.file.Files.createDirectory(old);
            java.nio.file.Files.createSymbolicLink(old.resolve("outside"), project);
            java.nio.file.Files.writeString(old.resolve("old-program"), "obsolete");
            var result = com.ai.codex.UpgradeResources.clearAfterExit(files, root, "/usr/lib/chatgpt", true);
            if (result.failures() != 0 || java.nio.file.Files.exists(old)
                    || !java.nio.file.Files.readString(project).equals("user project")
                    || !java.nio.file.Files.exists(root.resolve("usr/lib/chatgpt/ChatGPT")))
                throw new AssertionError("Android upgrade cleanup failed");
        } finally {
            try (var paths = java.nio.file.Files.walk(files)) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.delete(path);
            }
        }
    }
}
