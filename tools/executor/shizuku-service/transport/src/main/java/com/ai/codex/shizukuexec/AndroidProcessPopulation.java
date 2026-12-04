package com.ai.codex.shizukuexec;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;

/** System-reported Java app processes, pinned to their kernel start times.
 * This is an allowed population for recovery, never a claim that native
 * descendants are absent. The native owner must establish that independently.
 */
public final class AndroidProcessPopulation {
    private static final String SCHEMA = "codex.android-process-population.v1";
    private static final String SOURCE = "android.app.ActivityManager.getRunningAppProcesses";
    // Linux PID_MAX_LIMIT for a 64-bit kernel; shared with the native contract.
    private static final int PID_UPPER_EXCLUSIVE = 4 * 1024 * 1024;
    static final int MAX_ATTEMPTS = 3;
    private AndroidProcessPopulation() {}

    public static JSONObject capture(Context context) throws Exception {
        int uid = context.getApplicationInfo().uid;
        if (uid < 10000 || uid != Process.myUid())
            throw new SecurityException("Process population must belong to the application");
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) throw new SecurityException("Android process population service is unavailable");
        return capture(new Source() {
            @Override public List<Observation> observe() {
                var observed = manager.getRunningAppProcesses();
                if (observed == null) return null;
                List<Observation> result = new ArrayList<>();
                for (var item : observed) result.add(new Observation(item.pid, item.uid, item.processName));
                return result;
            }
            @Override public String stat(int pid) throws IOException {
                return Files.readString(Path.of("/proc", Integer.toString(pid), "stat"));
            }
            @Override public String selfStat() throws IOException { return Files.readString(Path.of("/proc/self/stat")); }
            @Override public String liveness(int pid) {
                // Signal zero observes only; EPERM is not proof a task disappeared.
                try { Os.kill(pid, 0); return "alive"; }
                catch (ErrnoException error) { return error.errno == OsConstants.ESRCH ? "absent" : "unknown"; }
            }
            @Override public void pause() throws InterruptedException { Thread.sleep(25); }
        }, uid, Process.myPid());
    }

    static final class Observation {
        final int pid, uid;
        final String name;
        Observation(int pid, int uid, String name) { this.pid = pid; this.uid = uid; this.name = name; }
        String key() { return pid + ":" + uid + ":" + name; }
    }
    interface Source {
        List<Observation> observe() throws Exception;
        String stat(int pid) throws IOException;
        String selfStat() throws IOException;
        String liveness(int pid);
        void pause() throws InterruptedException;
    }
    private static final class RetrySnapshot extends Exception {
        final String reason;
        final int pid;
        RetrySnapshot(String reason, int pid, Throwable cause) { super(cause); this.reason = reason; this.pid = pid; }
    }

    /** Retry whole fresh snapshots, never silently omit an unreadable peer. */
    static JSONObject capture(Source source, int uid, int self) throws Exception {
        if (uid < 10000 || self <= 0 || self >= PID_UPPER_EXCLUSIVE)
            throw new SecurityException("Invalid runtime process identity");
        RetrySnapshot last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Process observation interrupted");
            try { return sample(source, uid, self); }
            catch (RetrySnapshot changed) {
                last = changed;
                if (attempt < MAX_ATTEMPTS) source.pause();
            }
        }
        List<Observation> finalView = source.observe();
        int target = last.pid;
        boolean listed = finalView != null && finalView.stream().anyMatch(row -> row.uid == uid && row.pid == target);
        String liveness = source.liveness(last.pid);
        String reason = "proc_identity_unreadable".equals(last.reason) && "alive".equals(liveness)
                ? "live_process_not_visible" : last.reason;
        throw new ProcessPopulationUnavailableException(reason, self, last.pid, MAX_ATTEMPTS,
                listed, liveness, last.getCause());
    }

    private static List<Observation> population(Source source, int uid, int self) throws Exception {
        List<Observation> observed = source.observe();
        if (observed == null) throw new RetrySnapshot("android_population_unavailable", self, null);
        List<Observation> result = new ArrayList<>();
        Set<Integer> pids = new HashSet<>();
        Set<String> names = new HashSet<>();
        boolean hasRuntime = false;
        for (Observation item : observed) {
            if (item.uid != uid) continue;
            if (item.pid <= 0 || item.pid >= PID_UPPER_EXCLUSIVE || !pids.add(item.pid) || !names.add(item.name)
                    || !("com.ai.codex".equals(item.name) || "com.ai.codex:runtime".equals(item.name)))
                throw new SecurityException("Unexpected or duplicated Android process shares the app UID");
            result.add(item);
            if (item.pid == self && "com.ai.codex:runtime".equals(item.name)) hasRuntime = true;
        }
        if (!hasRuntime) throw new RetrySnapshot("current_runtime_not_listed", self, null);
        return result;
    }

    private static long identity(Source source, int pid, int self) throws RetrySnapshot {
        try {
            // A numeric self path can be filtered by hidepid/proc hooks. /proc/self
            // still supplies the current runtime's actual kernel start time.
            return startTime(pid == self ? source.selfStat() : source.stat(pid), pid);
        } catch (IOException unavailable) {
            throw new RetrySnapshot("proc_identity_unreadable", pid, unavailable);
        }
    }

    private static JSONObject sample(Source source, int uid, int self) throws Exception {
        // Positive control: an unreadable own identity cannot grant any exception.
        long ownStart = identity(source, self, self);
        List<Observation> observed = population(source, uid, self);
        JSONArray processes = new JSONArray();
        for (Observation item : observed) {
            long ticks = identity(source, item.pid, self);
            processes.put(new JSONObject().put("pid", item.pid).put("processName", item.name)
                    .put("startTimeTicks", ticks));
        }
        List<Observation> after = population(source, uid, self);
        Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
        for (Observation item : observed) beforeKeys.add(item.key());
        for (Observation item : after) afterKeys.add(item.key());
        if (!beforeKeys.equals(afterKeys)) throw new RetrySnapshot("android_population_changed", self, null);
        for (int i = 0; i < processes.length(); i++) {
            JSONObject row = processes.getJSONObject(i);
            int pid = row.getInt("pid");
            if (identity(source, pid, self) != row.getLong("startTimeTicks"))
                throw new RetrySnapshot("process_identity_changed", pid, null);
        }
        if (identity(source, self, self) != ownStart)
            throw new SecurityException("Runtime kernel identity changed during capture");
        JSONObject result = new JSONObject().put("schema", SCHEMA).put("source", SOURCE).put("processes", processes);
        validate(result);
        return result;
    }

    static long startTime(String stat, int pid) {
        int close = stat.lastIndexOf(')');
        if (pid <= 0 || !stat.startsWith(pid + " (") || close < 0 || close + 2 >= stat.length())
            throw new SecurityException("Malformed kernel process identity");
        String[] fields = stat.substring(close + 2).trim().split("\\s+");
        if (fields.length < 20 || !fields[19].matches("[0-9]+"))
            throw new SecurityException("Missing kernel process start time");
        long ticks = Long.parseLong(fields[19]);
        if (ticks <= 0) throw new SecurityException("Invalid kernel process start time");
        return ticks;
    }

    static void validate(JSONObject value) throws Exception {
        if (value.length() != 3 || !SCHEMA.equals(value.get("schema")) || !SOURCE.equals(value.get("source"))
                || !(value.get("processes") instanceof JSONArray))
            throw new SecurityException("Process population contract differs");
        JSONArray processes = value.getJSONArray("processes");
        if (processes.length() < 1 || processes.length() > 2)
            throw new SecurityException("Unexpected Android app process count");
        Set<Integer> pids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < processes.length(); i++) {
            JSONObject row = processes.getJSONObject(i);
            Object ticks = row.get("startTimeTicks");
            if (row.length() != 3 || !(row.get("pid") instanceof Integer) || row.getInt("pid") <= 0
                    || row.getInt("pid") >= PID_UPPER_EXCLUSIVE
                    || !(ticks instanceof Integer || ticks instanceof Long) || row.getLong("startTimeTicks") <= 0
                    || !(row.get("processName") instanceof String)
                    || !("com.ai.codex".equals(row.getString("processName")) || "com.ai.codex:runtime".equals(row.getString("processName")))
                    || !pids.add(row.getInt("pid")) || !names.add(row.getString("processName")))
                throw new SecurityException("Invalid or duplicated Android process identity");
        }
        if (!names.contains("com.ai.codex:runtime")) throw new SecurityException("Process population lacks runtime");
    }

    static void requireCurrent(Context context, JSONObject declared) throws Exception {
        validate(declared);
        JSONObject current = capture(context);
        JSONArray rows = declared.getJSONArray("processes"), now = current.getJSONArray("processes");
        if (rows.length() != now.length()) throw new SecurityException("Android app population changed before fork");
        for (int i = 0; i < rows.length(); i++) {
            boolean match = false;
            for (int j = 0; j < now.length(); j++) {
                JSONObject a = rows.getJSONObject(i), b = now.getJSONObject(j);
                if (a.getInt("pid") == b.getInt("pid") && a.getLong("startTimeTicks") == b.getLong("startTimeTicks")
                        && a.getString("processName").equals(b.getString("processName"))) match = true;
            }
            if (!match) throw new SecurityException("Android app identity changed before fork");
        }
    }
}
