package com.ai.codex;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** Fixed retired program locations only. Call after a ready session has fully stopped. */
public final class UpgradeResources {
    private UpgradeResources() { }
    public record Result(long entries, long bytes, int failures, List<String> removed, List<String> skipped) { }

    public static Result clearAfterExit(Path filesDirectory, Path guestDirectory, String desktop,
            boolean reachedReady) throws IOException {
        if (!reachedReady) return new Result(0, 0, 0, List.of(), List.of("session-not-ready"));
        Path files = filesDirectory.toRealPath(), root = guestDirectory.toRealPath();
        if (root.equals(files) || !root.startsWith(files)) throw new IOException("Guest root outside application files");
        if (desktop == null || !desktop.startsWith("/") || desktop.contains(".."))
            throw new IOException("Active desktop is unknown");
        Path active = root.resolve(desktop.substring(1)).normalize();
        if (!active.startsWith(root) || !active.toRealPath().equals(active))
            throw new IOException("Active desktop is not a real directory");
        for (String required : new String[]{"ChatGPT", "resources/app.asar", "resources/codex"})
            if (!Files.isRegularFile(active.resolve(required), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Active desktop is incomplete");
        Cleaner clean = new Cleaner(files);
        Path clients = root.resolve("usr/local/lib/codex/desktops");
        if (clean.realAncestors(clients) && Files.isDirectory(clients, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(clients)) {
                for (Path entry : entries) {
                    String name = entry.getFileName().toString();
                    if (!entry.equals(active) && (name.matches("[0-9]{2}\\.[0-9]{4}\\.[0-9]{4,6}-[0-9a-f]{16}")
                            || name.startsWith(".incoming-"))) clean.remove(entry);
                }
            }
        }
        // The bundled client is another complete copy when an update uses a
        // versioned desktop. Retain it if this session actually used it.
        Path bundled = root.resolve("usr/lib/chatgpt");
        if (!active.equals(bundled) && active.startsWith(clients)) clean.remove(bundled);
        // Users can explicitly refer to an old interpreter in their own MCP
        // configuration. In that case leave that runtime and its launchers.
        boolean referenced = legacyReferenced(root);
        if (referenced) clean.skipped.add("legacy-runtime-referenced-or-config-unreadable");
        else {
            for (String name : new String[]{"usr/local/libexec/codex", "usr/local/bin/codex-native",
                    "usr/local/lib/codex/codex_agent_context.py", "usr/local/share/codex/gnu-engine-installed.json",
                    "usr/local/share/codex/agent-environment.v1.json"}) clean.remove(root.resolve(name));
            clean.remove(files.resolve("native-runtime-v1"));
            for (String name : new String[]{"bin", "codex_tools.py", "proot_compat.py", "phone_relay.py", "installation.json"})
                clean.remove(files.resolve("codex-tools").resolve(name));
        }
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(files, ".codex-payload-update-*")) {
            for (Path entry : entries) clean.remove(entry);
        }
        return new Result(clean.entries, clean.bytes, clean.failures, List.copyOf(clean.removed), List.copyOf(clean.skipped));
    }

    private static boolean legacyReferenced(Path root) {
        Path homes = root.resolve("home");
        if (!Files.isDirectory(homes, LinkOption.NOFOLLOW_LINKS)) return true;
        try (DirectoryStream<Path> users = Files.newDirectoryStream(homes)) {
            for (Path home : users) {
                if (Files.isSymbolicLink(home)) return true;
                Path configHome = home.resolve(".codex"), config = configHome.resolve("config.toml");
                if (Files.isSymbolicLink(configHome)) return true;
                if (!Files.exists(config, LinkOption.NOFOLLOW_LINKS)) continue;
                if (!Files.isRegularFile(config, LinkOption.NOFOLLOW_LINKS) || Files.size(config) > 1048576) return true;
                String text = Files.readString(config);
                for (String legacy : new String[]{"native-runtime-v1", "codex-tools", "libexec/codex", "codex-native"})
                    if (text.contains(legacy)) return true;
            }
        } catch (IOException error) { return true; }
        return false;
    }

    private static final class Cleaner {
        final Path files;
        long entries, bytes;
        int failures;
        final List<String> removed = new ArrayList<>(), skipped = new ArrayList<>();
        Cleaner(Path files) { this.files = files; }
        boolean realAncestors(Path target) throws IOException {
            if (!target.normalize().startsWith(files) || target.equals(files)) return false;
            Path parent = target.getParent();
            while (!parent.equals(files)) {
                if (Files.isSymbolicLink(parent)) return false;
                parent = parent.getParent();
                if (parent == null) return false;
            }
            return true;
        }
        void remove(Path target) {
            String label = files.relativize(target).toString();
            try {
                if (!realAncestors(target)) { skipped.add(label); return; }
                if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
                Files.walkFileTree(target, new SimpleFileVisitor<Path>() {
                    private void unlink(Path path, long size) {
                        try { Files.delete(path); entries++; bytes += size; }
                        catch (IOException error) { failures++; }
                    }
                    @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) throws IOException {
                        if (!Files.getOwner(path, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(files))) {
                            failures++; return FileVisitResult.SKIP_SUBTREE;
                        }
                        // Distribution trees may contain read-only directories.
                        var permissions = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS);
                        permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);
                        permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
                        Files.setPosixFilePermissions(path, permissions);
                        return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
                        unlink(path, attrs.isRegularFile() ? attrs.size() : 0); return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult visitFileFailed(Path path, IOException error) {
                        failures++; return FileVisitResult.CONTINUE;
                    }
                    @Override public FileVisitResult postVisitDirectory(Path path, IOException error) {
                        if (error != null) failures++;
                        unlink(path, 0); return FileVisitResult.CONTINUE;
                    }
                });
                if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) removed.add(label);
            } catch (IOException error) { failures++; }
        }
    }
}
