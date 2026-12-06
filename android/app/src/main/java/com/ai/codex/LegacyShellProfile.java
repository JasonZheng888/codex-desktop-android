package com.ai.codex;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.regex.Pattern;

/** Retires only PATH blocks written by the removed local-tools installer. */
public final class LegacyShellProfile {
    private LegacyShellProfile() { }
    private static final String BEGIN = "# codex:local-tools:v1 begin";
    private static final String END = "# codex:local-tools:v1 end";
    private static final Pattern BLOCK = Pattern.compile("(?m)^" + Pattern.quote(BEGIN)
            + "\\r?\\n(?:(?!^" + Pattern.quote(BEGIN) + "$)[\\s\\S])*?^"
            + Pattern.quote(END) + "(?:\\r?\\n|$)");

    static String withoutManagedPath(String text) {
        // An incomplete marker must never consume the user's remaining profile.
        int begins = text.split(Pattern.quote(BEGIN), -1).length - 1;
        int ends = text.split(Pattern.quote(END), -1).length - 1;
        if (begins != ends) return text;
        return BLOCK.matcher(text).replaceAll("");
    }

    public static void migrate(Path home) throws IOException {
        for (String name : new String[]{".profile", ".bashrc"}) {
            Path file = home.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 65536) continue;
            if (!Files.getOwner(file, LinkOption.NOFOLLOW_LINKS).equals(Files.getOwner(home))) continue;
            if (((Number)Files.getAttribute(file, "unix:nlink", LinkOption.NOFOLLOW_LINKS)).longValue() != 1) continue;
            String before = Files.readString(file, StandardCharsets.UTF_8), after = withoutManagedPath(before);
            if (before.equals(after)) continue;
            Path stage = Files.createTempFile(home, ".profile-migration-", ".tmp");
            try {
                Files.writeString(stage, after, StandardCharsets.UTF_8);
                Files.setPosixFilePermissions(stage, Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS));
                Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(stage); }
        }
    }
}
