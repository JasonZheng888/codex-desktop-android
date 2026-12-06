package com.ai.codex.termux;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/** Installation-path relocation only; executable sizes and ELF offsets stay fixed. */
public final class PrefixRelocator {
    private PrefixRelocator() { }

    public static long copy(InputStream input, OutputStream output, String from, String to,
                            MessageDigest sourceDigest) throws IOException {
        byte[] before = from.getBytes(StandardCharsets.UTF_8), after = to.getBytes(StandardCharsets.UTF_8);
        if (before.length == 0 || before.length != after.length)
            throw new IOException("Termux prefix relocation must preserve byte length");
        byte[] buffer = new byte[65536 + before.length];
        int pending = 0;
        long total = 0;
        while (true) {
            int count = input.read(buffer, pending, 65536);
            boolean eof = count == -1;
            if (count == 0) continue;
            if (!eof) {
                sourceDigest.update(buffer, pending, count);
                total += count;
                pending += count;
            }
            int limit = eof ? pending : Math.max(0, pending - before.length + 1);
            int position = 0;
            int run = 0;
            while (position < limit) {
                if (buffer[position] == before[0] && position + before.length <= pending
                        && Arrays.equals(buffer, position, position + before.length, before, 0, before.length)) {
                    output.write(buffer, run, position - run);
                    output.write(after);
                    position += before.length;
                    run = position;
                } else position++;
            }
            output.write(buffer, run, position - run);
            System.arraycopy(buffer, position, buffer, 0, pending - position);
            pending -= position;
            if (eof) return total;
        }
    }
}
