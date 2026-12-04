package com.termux.x11;

import android.content.Context;
import android.os.SystemClock;
import android.util.AtomicFile;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bounded private lifecycle metadata. Never records keys, text, coordinates or screen content. */
public final class InputRecoveryDiagnostics {
    private static final int MAX_ROWS = 128, MAX_BYTES = 65536;
    private static final String SCHEMA = "codex.desktop-input-events.v1";
    private static final ArrayDeque<JSONObject> rows = new ArrayDeque<>();
    private static final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Codex-input-diagnostics");
        thread.setDaemon(true);
        return thread;
    });
    private static AtomicFile file;
    private static boolean writerScheduled;
    private static long generation;
    private InputRecoveryDiagnostics() {}

    public static synchronized void initialize(Context context) {
        if (file != null) return;
        file = new AtomicFile(new File(context.getApplicationContext().getFilesDir(), "desktop-input-events.json"));
        try (FileInputStream input = file.openRead()) {
            byte[] bytes = new byte[MAX_BYTES + 1];
            int total = 0, count;
            while (total < bytes.length && (count = input.read(bytes, total, bytes.length - total)) > 0) total += count;
            if (total > MAX_BYTES) return;
            JSONObject saved = new JSONObject(new String(bytes, 0, total, StandardCharsets.UTF_8));
            if (!SCHEMA.equals(saved.optString("schema"))) return;
            JSONArray previous = saved.getJSONArray("rows");
            for (int i = Math.max(0, previous.length() - MAX_ROWS); i < previous.length(); i++) {
                JSONObject row = previous.getJSONObject(i);
                if (row.length() == 7 && row.has("event") && row.has("timestampMs") && row.has("uptimeMs")
                        && row.has("connected") && row.has("focused") && row.has("surfaceValid") && row.has("released"))
                    rows.add(row);
            }
        } catch (Exception unavailable) { /* No prior snapshot on first launch. */ }
    }

    static synchronized void record(String event, LorieView view, int released) {
        try {
            if (!event.matches("[a-z_]{1,32}")) return;
            JSONObject row = new JSONObject().put("event", event).put("timestampMs", System.currentTimeMillis())
                    .put("uptimeMs", SystemClock.uptimeMillis()).put("connected", view != null && view.connected())
                    .put("focused", view != null && view.hasWindowFocus())
                    .put("surfaceValid", view != null && view.getHolder().getSurface().isValid())
                    .put("released", released);
            rows.add(row);
            while (rows.size() > MAX_ROWS) rows.removeFirst();
            generation++;
            Log.d("CodexInput", row.toString());
            if (file != null && !writerScheduled) { writerScheduled = true; writer.execute(InputRecoveryDiagnostics::persist); }
        } catch (Exception | LinkageError unavailable) { Log.w("CodexInput", "Input diagnostic unavailable"); }
    }

    public static synchronized String snapshot() {
        try { return new JSONObject().put("schema", SCHEMA).put("maxRows", MAX_ROWS)
                .put("rows", new JSONArray(rows)).toString(); }
        catch (Exception unavailable) { return "{\"schema\":\"" + SCHEMA + "\",\"rows\":[]}"; }
    }

    private static void persist() {
        while (true) {
            byte[] bytes;
            long current;
            synchronized (InputRecoveryDiagnostics.class) {
                bytes = snapshot().getBytes(StandardCharsets.UTF_8);
                current = generation;
            }
            FileOutputStream output = null;
            try {
                if (bytes.length > MAX_BYTES) throw new IllegalStateException("Input diagnostic limit exceeded");
                output = file.startWrite();
                output.write(bytes);
                file.finishWrite(output);
            } catch (Exception failure) {
                if (output != null) file.failWrite(output);
                synchronized (InputRecoveryDiagnostics.class) { writerScheduled = false; }
                Log.w("CodexInput", "Could not retain bounded input diagnostic");
                return;
            }
            synchronized (InputRecoveryDiagnostics.class) {
                if (current == generation) { writerScheduled = false; return; }
            }
        }
    }
}
