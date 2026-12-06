package com.ai.codex;

import java.nio.file.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class LegacyShellProfileTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String BLOCK = "# codex:local-tools:v1 begin\nexport PATH=old:$PATH\n# codex:local-tools:v1 end\n";
    @Test public void removesOnlyCompleteManagedBlocksAndPreservesUserText() {
        assertEquals("export USER_VAR=1\n# user settings\n", LegacyShellProfile.withoutManagedPath("export USER_VAR=1\n" + BLOCK + "# user settings\n"));
        assertEquals("user\r\n", LegacyShellProfile.withoutManagedPath(BLOCK.replace("\n", "\r\n") + "user\r\n"));
        assertEquals("user\n", LegacyShellProfile.withoutManagedPath(BLOCK + BLOCK + "user\n"));
        String incomplete = "# codex:local-tools:v1 begin\nuser\n";
        assertEquals(incomplete, LegacyShellProfile.withoutManagedPath(incomplete));
    }
    @Test public void migratesAtomicallyButLeavesSymlinksAndHardlinksUntouched() throws Exception {
        Path home = temp.newFolder("home").toPath();
        Path profile = Files.writeString(home.resolve(".profile"), BLOCK + "user\n");
        var permissions = Files.getPosixFilePermissions(profile);
        Path external = Files.writeString(temp.getRoot().toPath().resolve("external"), BLOCK);
        Files.createSymbolicLink(home.resolve(".bashrc"), external);
        LegacyShellProfile.migrate(home);
        assertEquals("user\n", Files.readString(profile));
        assertEquals(permissions, Files.getPosixFilePermissions(profile));
        assertEquals(BLOCK, Files.readString(external));
        Files.delete(profile);
        Files.createLink(profile, external);
        LegacyShellProfile.migrate(home);
        assertEquals(BLOCK, Files.readString(profile));
    }
}
