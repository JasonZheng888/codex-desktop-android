package com.ai.codex.termux;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.Os;
import android.util.Log;
import com.ai.codex.InputStreams;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only transports the CLI's standard streams. Never handles tool RPCs or approvals. */
public final class TermuxCliBridge implements AutoCloseable {
    private static final int MAX_FRAME = 65536;
    private final TermuxRuntime runtime;
    private final LocalServerSocket listener;
    private final ExecutorService workers = Executors.newCachedThreadPool();
    private final Set<LocalSocket> sockets = new HashSet<>();
    private final Set<Process> processes = new HashSet<>();
    private boolean closed;
    public final String socketName;
    public final String token;
    private final java.util.function.Consumer<Throwable> failure;

    public TermuxCliBridge(TermuxRuntime runtime, java.util.function.Consumer<Throwable> failure) throws Exception {
        this.runtime = runtime;
        this.failure = failure;
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        StringBuilder encoded = new StringBuilder();
        for (byte b : secret) encoded.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        token = encoded.toString();
        socketName = "codex-termux-" + android.os.Process.myUid() + "-" + token.substring(0, 24);
        listener = new LocalServerSocket(socketName);
        workers.execute(this::accept);
    }

    private void accept() {
        while (true) {
            try {
                LocalSocket socket = listener.accept();
                synchronized (this) {
                    if (closed || sockets.size() >= 32
                            || socket.getPeerCredentials().getUid() != android.os.Process.myUid()) {
                        socket.close();
                        continue;
                    }
                    sockets.add(socket);
                    // Submission and shutdown share one lock: an accepted socket
                    // must not be orphaned between registration and scheduling.
                    workers.execute(() -> serve(socket));
                }
            } catch (IOException error) {
                synchronized (this) {
                    if (!closed) {
                        Log.e("Codex-Termux", "CLI transport listener stopped", error);
                        failure.accept(error);
                    }
                }
                return;
            }
        }
    }

    private void serve(LocalSocket socket) {
        Process child = null;
        try (socket;
             DataInputStream input = new DataInputStream(socket.getInputStream());
             DataOutputStream output = new DataOutputStream(socket.getOutputStream())) {
            socket.setSoTimeout(10000);
            int headerSize = input.readInt();
            if (headerSize < 2 || headerSize > MAX_FRAME) throw new IOException("Invalid CLI launch header");
            byte[] header = InputStreams.readNBytes(input, headerSize);
            if (header.length != headerSize) throw new EOFException();
            JSONObject request = new JSONObject(new String(header, StandardCharsets.UTF_8));
            boolean terminal = "codex.termux.terminal.v1".equals(request.getString("schema"));
            if ((!terminal && !"codex.termux.stdio.v1".equals(request.getString("schema")))
                    || !token.equals(request.getString("token"))) throw new IOException("CLI transport authentication failed");
            socket.setSoTimeout(0);
            JSONArray arguments = request.getJSONArray("args");
            if (arguments.length() > 256) throw new IOException("Too many CLI arguments");
            ArrayList<String> command = new ArrayList<>();
            command.add("/system/bin/linker64");
            if (terminal) {
                if (arguments.length()!=0) throw new IOException("Unexpected integrated terminal arguments");
                command.add(new File(runtime.prefix, "bin/python3").getPath());
                command.add("-I"); command.add("-B"); command.add(runtime.terminalHelper().getPath()); command.add("--host-pty");
            } else command.add(new File(runtime.prefix, "bin/codex").getPath());
            for (int i = 0; i < arguments.length(); i++) {
                String value = arguments.getString(i);
                if (value.indexOf('\0') >= 0 || value.length() > 16384) throw new IOException("Invalid CLI argument");
                command.add(value);
            }
            File cwd = new File(request.getString("cwd"));
            if (!cwd.isAbsolute() || !cwd.isDirectory()) throw new IOException("CLI working directory is unavailable");
            ProcessBuilder builder = new ProcessBuilder(command).directory(cwd);
            builder.environment().clear();
            JSONObject environment = request.optJSONObject("env");
            if (!terminal && environment != null) {
                for (Iterator<String> names = environment.keys(); names.hasNext();) {
                    String name = names.next();
                    // Desktop feature flags and proxy settings pass through unchanged.
                    // Never import Debian's loader, shell, PATH or native executor bootstrap.
                    if ((name.startsWith("CODEX_") && !name.startsWith("CODEX_NATIVE_"))
                            || name.startsWith("OPENAI_") || name.matches("(?i)(https?|all|no)_proxy")) {
                        String value = environment.getString(name);
                        if (value.indexOf('\0') >= 0) throw new IOException("Invalid CLI environment");
                        if (name.equals("CODEX_APP_TOOLS_PIPE_PATH") || name.equals("CODEX_ELECTRON_RESOURCES_PATH"))
                            value = runtime.desktopPath(value);
                        builder.environment().put(name, value);
                    }
                }
            }
            builder.environment().putAll(runtime.environment());
            if (terminal) {
                builder.environment().put("TERM","xterm-256color");
                builder.environment().put("COLORTERM","truecolor");
                builder.environment().put("TERMUX_EXEC__PROC_SELF_EXE",command.get(1));
            }
            synchronized (this) {
                if (closed) throw new IOException("CLI transport is stopping");
                child = builder.start();
                processes.add(child);
            }
            Process active = child;
            CompletableFuture<Void> stdout = pump(active.getInputStream(), output, 1);
            CompletableFuture<Void> stderr = pump(active.getErrorStream(), output, 2);
            CompletableFuture<Void> stdin = CompletableFuture.runAsync(() -> {
                try {
                    while (active.isAlive()) {
                        int kind = input.readUnsignedByte(), length = input.readInt();
                        if (length < 0 || length > MAX_FRAME) throw new IOException("CLI frame exceeds bound");
                        byte[] data = InputStreams.readNBytes(input, length);
                        if (data.length != length) throw new EOFException();
                        if (kind == 0 && length > 0) {
                            active.getOutputStream().write(data);
                            active.getOutputStream().flush();
                        } else if (kind == 0 && length == 0) {
                            active.getOutputStream().close();
                        } else if (kind == 4 && length == 0) {
                            active.destroy();
                        } else throw new IOException("Unknown CLI stream frame");
                    }
                } catch (IOException disconnected) { active.destroy(); }
            }, workers);
            int code = active.waitFor();
            stdout.get(10, TimeUnit.SECONDS);
            stderr.get(10, TimeUnit.SECONDS);
            byte[] result = java.nio.ByteBuffer.allocate(4).putInt(code).array();
            frame(output, 3, result, result.length);
            // Closing the peer unblocks its input pump, including an idle app-server.
            socket.shutdownInput();
        } catch (Exception error) {
            // CLI arguments, environment, protocol data and credentials are never logged.
            Log.w("Codex-Termux", "CLI stream ended: " + error.getClass().getSimpleName());
        } finally {
            if (child != null) {
                child.destroy();
                try { if (!child.waitFor(3, TimeUnit.SECONDS)) child.destroyForcibly().waitFor(); }
                catch (InterruptedException interrupted) { child.destroyForcibly(); Thread.currentThread().interrupt(); }
            }
            synchronized (this) { sockets.remove(socket); processes.remove(child); }
        }
    }

    private CompletableFuture<Void> pump(InputStream input, DataOutputStream output, int kind) {
        return CompletableFuture.runAsync(() -> {
            try (input) {
                byte[] data = new byte[MAX_FRAME];
                int count;
                while ((count = input.read(data)) != -1) frame(output, kind, data, count);
            } catch (IOException error) { throw new java.util.concurrent.CompletionException(error); }
        }, workers);
    }

    private static void frame(DataOutputStream output, int kind, byte[] data, int count) throws IOException {
        synchronized (output) {
            output.writeByte(kind);
            output.writeInt(count);
            output.write(data, 0, count);
            output.flush();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        // On Android, closing the descriptor alone does not wake a thread
        // already blocked in accept(2). Shut down the socket before close.
        try { android.system.Os.shutdown(listener.getFileDescriptor(), android.system.OsConstants.SHUT_RDWR); }
        catch (android.system.ErrnoException ignored) { }
        try { listener.close(); } catch (IOException ignored) { }
        for (Process process : processes) process.destroy();
        for (LocalSocket socket : sockets) {
            try { socket.shutdownInput(); } catch (IOException ignored) { }
            try { socket.shutdownOutput(); } catch (IOException ignored) { }
            try { socket.close(); } catch (IOException ignored) { }
        }
        workers.shutdown();
    }

    public void awaitStopped() throws Exception {
        if (!workers.awaitTermination(20, TimeUnit.SECONDS)) {
            synchronized (this) { for (Process process : processes) process.destroyForcibly(); }
            if (!workers.awaitTermination(10, TimeUnit.SECONDS))
                throw new IOException("Termux CLI processes have not stopped");
        }
        synchronized (this) {
            if (!processes.isEmpty() || !sockets.isEmpty()) throw new IOException("Termux CLI cleanup is incomplete");
        }
    }
}
