package com.ai.codex.shizukuexec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.List;
import static org.junit.Assert.*;

public final class AndroidProcessPopulationTest {
    private JSONObject row(int pid, String name) throws Exception {
        return new JSONObject().put("pid", pid).put("startTimeTicks", 1234L).put("processName", name);
    }
    private JSONObject population(JSONObject... rows) throws Exception {
        return new JSONObject().put("schema", "codex.android-process-population.v1")
                .put("source", "android.app.ActivityManager.getRunningAppProcesses").put("processes", new JSONArray(rows));
    }
    @Test public void pinsStartTimeDespiteParenthesesAndSpacesInComm() {
        String tail = "S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 123456 20";
        assertEquals(123456, AndroidProcessPopulation.startTime("42 (name ) (test) " + tail, 42));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.startTime("42 (ok) " + tail, 43));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.startTime("42 (ok) S 1 2", 42));
    }
    @Test public void onlyExactBoundedJavaPopulationIsAccepted() throws Exception {
        AndroidProcessPopulation.validate(population(row(42, "com.ai.codex:runtime")));
        AndroidProcessPopulation.validate(new JSONObject(population(row(42, "com.ai.codex:runtime"), row(43, "com.ai.codex")).toString()));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population()));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population(row(43, "com.ai.codex"))));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population(row(42, "com.ai.codex:runtime"), row(42, "com.ai.codex"))));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population(row(42, "com.ai.codex:runtime"), row(43, "python"))));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population(row(42, "com.ai.codex:runtime"), row(43, "com.ai.codex:runtime"))));
    }
    @Test public void rejectsCoercionsAndAdditionalAuthority() throws Exception {
        for (Object ticks : new Object[] {"1234", 1.0, true, -1L, 0L}) {
            JSONObject value = population(row(42, "com.ai.codex:runtime").put("startTimeTicks", ticks));
            assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(value));
        }
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(population(row(42, "com.ai.codex:runtime").put("allowChildren", true))));
    }
    @Test public void requiresTheExactOsSourceAndKernelPidRange() throws Exception {
        JSONObject missing = population(row(42, "com.ai.codex:runtime"));
        missing.remove("source");
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(missing));
        assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(
                population(row(42, "com.ai.codex:runtime")).put("source", "model")));
        for (Object pid : new Object[] {"42", 42.0, true, 0, -1, 4 * 1024 * 1024, Integer.MAX_VALUE}) {
            JSONObject value = population(row(42, "com.ai.codex:runtime").put("pid", pid));
            assertThrows(SecurityException.class, () -> AndroidProcessPopulation.validate(value));
        }
        AndroidProcessPopulation.validate(population(row(4 * 1024 * 1024 - 1, "com.ai.codex:runtime")));
    }

    private static String stat(int pid, long start) {
        return pid + " (app) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 " + start + " 20";
    }
    private static AndroidProcessPopulation.Observation runtime() {
        return new AndroidProcessPopulation.Observation(42, 10273, "com.ai.codex:runtime");
    }
    private static AndroidProcessPopulation.Observation peer(int pid) {
        return new AndroidProcessPopulation.Observation(pid, 10273, "com.ai.codex");
    }
    private static class Source implements AndroidProcessPopulation.Source {
        int pauses, reads, observations;
        boolean peerMissing, selfMissing, peerGone;
        String alive = "alive";
        @Override public List<AndroidProcessPopulation.Observation> observe() {
            observations++;
            return peerGone ? List.of(runtime()) : List.of(runtime(), peer(43));
        }
        @Override public String stat(int pid) throws IOException {
            assertNotEquals("Runtime must use /proc/self, not a filtered numeric path", 42, pid);
            reads++;
            if (peerMissing) throw new NoSuchFileException("/proc/" + pid + "/stat");
            return AndroidProcessPopulationTest.stat(pid, 200);
        }
        @Override public String selfStat() throws IOException {
            if (selfMissing) throw new NoSuchFileException("/proc/self/stat");
            return AndroidProcessPopulationTest.stat(42, 100);
        }
        @Override public String liveness(int pid) { return alive; }
        @Override public void pause() throws InterruptedException { pauses++; }
    }
    private JSONObject capture(Source source) throws Exception {
        return AndroidProcessPopulation.capture(source, 10273, 42);
    }

    @Test public void readsOwnKernelIdentityThroughSelfAndPinsPeerTwice() throws Exception {
        Source source = new Source();
        JSONObject observed = capture(source);
        assertEquals(2, observed.getJSONArray("processes").length());
        assertEquals(100, observed.getJSONArray("processes").getJSONObject(0).getLong("startTimeTicks"));
        assertEquals(2, source.reads);
        assertEquals(0, source.pauses);
    }
    @Test public void resamplesWholePopulationWhenPeerExitsDuringStatRead() throws Exception {
        Source source = new Source() {
            @Override public String stat(int pid) throws IOException {
                peerGone = true;
                throw new NoSuchFileException("/proc/" + pid + "/stat");
            }
        };
        assertEquals(1, capture(source).getJSONArray("processes").length());
        assertEquals(1, source.pauses);
    }
    @Test public void persistentInvisibleLivePeerIsNeverOmittedOrReportedDead() {
        Source source = new Source();
        source.peerMissing = true;
        ProcessPopulationUnavailableException error = assertThrows(ProcessPopulationUnavailableException.class,
                () -> capture(source));
        assertEquals("live_process_not_visible", error.reason());
        assertEquals(42, error.runtimePid());
        assertEquals(43, error.targetPid());
        assertTrue(error.listedByAndroid());
        assertEquals("alive", error.liveness());
        assertEquals(3, error.attempts());
        assertEquals(3, source.reads);
        assertEquals(2, source.pauses);
        assertTrue(error.getCause() instanceof NoSuchFileException);
    }
    @Test public void unknownSignalPermissionCannotTurnUnreadablePeerIntoAnExit() {
        Source source = new Source();
        source.peerMissing = true;
        source.alive = "unknown";
        ProcessPopulationUnavailableException error = assertThrows(ProcessPopulationUnavailableException.class,
                () -> capture(source));
        assertEquals("proc_identity_unreadable", error.reason());
        assertEquals("unknown", error.liveness());
        assertTrue(error.listedByAndroid());
    }
    @Test public void pidReuseDuringCaptureDiscardsTheOldStartTime() throws Exception {
        Source source = new Source() {
            @Override public String stat(int pid) {
                return AndroidProcessPopulationTest.stat(pid, ++reads == 1 ? 200 : 300);
            }
        };
        JSONObject observed = capture(source);
        assertEquals(300, observed.getJSONArray("processes").getJSONObject(1).getLong("startTimeTicks"));
        assertEquals(1, source.pauses);
    }
    @Test public void changedAndroidPopulationRequiresACompletelyNewSnapshot() throws Exception {
        Source source = new Source() {
            @Override public List<AndroidProcessPopulation.Observation> observe() {
                return ++observations == 1 ? List.of(runtime(), peer(43)) : List.of(peer(44), runtime());
            }
        };
        JSONObject observed = capture(source);
        assertEquals(44, observed.getJSONArray("processes").getJSONObject(0).getInt("pid"));
        assertEquals(1, source.pauses);
    }
    @Test public void ownIdentityRemainsAMandatoryPositiveControl() {
        Source source = new Source();
        source.selfMissing = true;
        ProcessPopulationUnavailableException error = assertThrows(ProcessPopulationUnavailableException.class,
                () -> capture(source));
        assertEquals(42, error.targetPid());
        assertEquals(0, source.reads);
    }
    @Test public void neverRetriesAMalformedKernelIdentityOrAnUnexpectedUidPeer() {
        Source malformed = new Source() {
            @Override public String stat(int pid) { return AndroidProcessPopulationTest.stat(99, 200); }
        };
        assertThrows(SecurityException.class, () -> capture(malformed));
        assertEquals(0, malformed.pauses);
        Source unexpected = new Source() {
            @Override public List<AndroidProcessPopulation.Observation> observe() {
                return List.of(runtime(), new AndroidProcessPopulation.Observation(43, 10273, "unrecognised"));
            }
        };
        assertThrows(SecurityException.class, () -> capture(unexpected));
        assertEquals(0, unexpected.pauses);
    }
    @Test public void cancellationDuringResamplingIsNotWrappedAsAVisibilityFailure() {
        Source source = new Source() {
            @Override public void pause() throws InterruptedException { throw new InterruptedException("cancelled"); }
        };
        source.peerMissing = true;
        assertThrows(InterruptedException.class, () -> capture(source));
    }
}
