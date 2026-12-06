package com.ai.codex;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.ai.codex.install.GuestIdentity;
import com.ai.codex.termux.TermuxCliBridge;
import com.ai.codex.termux.TermuxRuntime;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Owns the embedded Termux environment and the desktop's CLI stdio transport. */
public final class CodexBackendRuntime {
    public static final String ACTION_PREPARE = "com.ai.codex.action.PREPARE_NATIVE_EXECUTOR";
    private static final RuntimeExitGate EXIT_GATE = new RuntimeExitGate();
    private final Context context;
    private final long generation;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final CompletableFuture<Throwable> failure = new CompletableFuture<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private CompletableFuture<Endpoint> preparing;
    private TermuxCliBridge bridge;
    private boolean closing;

    public record Endpoint(TermuxRuntime runtime, String socket, String token) {
        public String workspace() { return runtime.projects.getPath(); }
        public String home() { return runtime.home.getPath(); }
        public String codexHome() { return runtime.codexHome.getPath(); }
        public String prefix() { return runtime.prefix.getPath(); }
    }

    public CodexBackendRuntime(Context context) {
        this.context = context.getApplicationContext();
        if (!(context.getPackageName() + ":runtime").equals(android.app.Application.getProcessName()))
            throw new IllegalStateException("The Termux backend must belong to the runtime service");
        generation = EXIT_GATE.register();
    }

    public CompletableFuture<Endpoint> prepare() {
        try { return prepare(GuestIdentity.load(new File(context.getFilesDir(), "debian").toPath()).home); }
        catch (Exception error) { return CompletableFuture.failedFuture(error); }
    }

    public synchronized CompletableFuture<Endpoint> prepare(String guestHome) {
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("Termux backend is stopping"));
        if (preparing != null) return preparing;
        preparing = new CompletableFuture<>();
        work.execute(() -> {
            try {
                if (!TermuxRuntime.selected(context)) throw new IllegalStateException("This APK has no embedded Termux runtime");
                TermuxRuntime runtime = new TermuxRuntime(context, guestHome);
                runtime.install();
                synchronized (this) {
                    if (closing) throw new InterruptedException("Termux startup cancelled");
                    bridge = new TermuxCliBridge(runtime, failure::complete);
                    preparing.complete(new Endpoint(runtime, bridge.socketName, bridge.token));
                }
            } catch (Exception error) {
                Throwable reported = error instanceof InterruptedException ? error : new BackendInitializationException(error);
                preparing.completeExceptionally(reported);
                failure.complete(reported);
            }
        });
        return preparing;
    }

    public CompletableFuture<Throwable> failure() { return failure; }

    public synchronized CompletableFuture<Void> requestStop() {
        if (closing) return closed;
        closing = true;
        if (preparing != null && !preparing.isDone())
            preparing.completeExceptionally(new IllegalStateException("Termux backend stop requested"));
        work.execute(() -> {
            try {
                if (bridge != null) { bridge.close(); bridge.awaitStopped(); }
                EXIT_GATE.markClean(generation);
                closed.complete(null);
                new Handler(Looper.getMainLooper()).post(EXIT_GATE::runExitIfClean);
            } catch (Exception error) { closed.completeExceptionally(error); }
            finally { work.shutdown(); }
        });
        return closed;
    }

    public void shutdownAfterCleanup(Runnable exit) {
        EXIT_GATE.requestExit(generation, exit);
        requestStop().thenRun(() -> new Handler(Looper.getMainLooper()).post(EXIT_GATE::runExitIfClean));
    }
}
