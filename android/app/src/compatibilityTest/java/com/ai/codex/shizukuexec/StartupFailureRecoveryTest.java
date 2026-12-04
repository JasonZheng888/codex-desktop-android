package com.ai.codex.shizukuexec;

import com.ai.codex.RuntimeRecoveryPolicy;
import com.ai.codex.RuntimeStartupFailure;
import com.ai.codex.RuntimeShutdownGate;
import java.io.IOException;
import java.util.concurrent.ExecutionException;
import org.junit.Test;
import static org.junit.Assert.*;

public final class StartupFailureRecoveryTest {
    @Test public void bothPreparationFailureCallbackOrdersRemainSuspendedAfterCleanup() throws Exception {
        for (boolean workerAlreadyExited : new boolean[] {false, true}) {
            var policy = new RuntimeRecoveryPolicy("boot");
            policy.userStarted(1, false);
            policy.launching();
            policy.startupRejected();
            var gate = new RuntimeShutdownGate();
            long generation = gate.begin(!workerAlreadyExited);
            if (workerAlreadyExited) {
                assertEquals(RuntimeShutdownGate.Action.STOP_SERVICE, gate.nativeCompleted(generation, null));
            } else {
                assertEquals(RuntimeShutdownGate.Action.WAIT, gate.nativeCompleted(generation, null));
                assertEquals(RuntimeShutdownGate.Action.STOP_SERVICE, gate.workspaceExited(generation));
            }
            // A late failure/ready/timer callback cannot create another launch.
            assertEquals(-1, policy.failed(100));
            policy.ready(101);
            assertFalse(policy.permitsRecovery());
            assertEquals(-1, RuntimeRecoveryPolicy.restore(policy.snapshot(), "boot").serviceRecreated(102));
        }
    }

    @Test public void rejectionCancelsPreviouslyScheduledCrashRetryWithoutResettingUserIntent() throws Exception {
        var policy = new RuntimeRecoveryPolicy("boot");
        policy.userStarted(1, false);
        policy.launching();
        long retry = policy.failed(100);
        policy.startupRejected();
        assertTrue(policy.desiredRunning());
        assertEquals(-1, policy.serviceRecreated(100 + retry));
        assertEquals(-1, RuntimeRecoveryPolicy.restore(policy.snapshot(), "boot").failed(100 + retry));
        policy.userStopped();
        policy.startupRejected();
        assertFalse(policy.desiredRunning());
        assertEquals(-1, policy.serviceRecreated(1_000_000));
    }

    @Test public void aGenericErrorMessageCannotImpersonateATypedPersistentRefusal() {
        assertNull(RuntimeStartupFailure.persistentCause(new IOException("uid_mismatch seccomp_unsupported")));
        assertThrows(IllegalArgumentException.class, () -> RuntimeStartupFailure.message(new IOException("bad startup")));
    }

    @Test public void resampledPopulationFailureSuspendsUntilExplicitRetry() throws Exception {
        var failure = new ProcessPopulationUnavailableException("peer_proc_invisible", 100, 101, 3,
                true, "present", new IOException("missing proc"));
        Throwable wrapped = new ExecutionException(new IllegalStateException("preparing", failure));
        assertSame(failure, RuntimeStartupFailure.persistentCause(wrapped));
        assertTrue(RuntimeStartupFailure.message(wrapped).contains("101"));
        RuntimeRecoveryPolicy policy = new RuntimeRecoveryPolicy("boot");
        policy.userStarted(1, false);
        policy.launching();
        policy.startupRejected();
        assertTrue(policy.desiredRunning());
        assertFalse(policy.permitsRecovery());
        var restored = RuntimeRecoveryPolicy.restore(policy.snapshot(), "boot");
        assertEquals(-1, restored.serviceRecreated(100));
        assertEquals(-1, restored.failed(100));
        assertEquals(-1, RuntimeRecoveryPolicy.restore(policy.snapshot(), "next-boot").serviceRecreated(1));
        restored.userStarted(200, false);
        assertEquals(0, restored.serviceRecreated(200));
        assertTrue(restored.permitsRecovery());
    }

    @Test public void realAdmissionMismatchIsExplicitRatherThanCrashRecovery() {
        var failure = new ApplicationAdmissionException("uid_mismatch", "uid=0/0/0", 0, 76);
        Throwable wrapped = new IllegalStateException("endpoint", failure);
        assertSame(failure, RuntimeStartupFailure.persistentCause(wrapped));
        assertTrue(RuntimeStartupFailure.message(wrapped).contains("uid_mismatch"));
        assertTrue(RuntimeStartupFailure.message(wrapped).contains("uid=0/0/0"));
    }

    @Test public void transientKernelObservationAndOrdinaryCrashesKeepBoundedRetry() {
        var failure = new ApplicationAdmissionException("seccomp_unavailable", "seccomp=-1", 4, 90);
        assertNull(RuntimeStartupFailure.persistentCause(new ExecutionException(failure)));
        assertNull(RuntimeStartupFailure.persistentCause(new IOException("lost transport")));
        var policy = new RuntimeRecoveryPolicy("boot");
        policy.userStarted(1, false);
        policy.launching();
        assertTrue(policy.failed(100) > 0);
    }

    @Test public void circularCauseAndStoppedStateCannotCreateRecoveryAuthority() {
        var first = new IOException("first");
        var second = new IOException("second", first);
        first.initCause(second);
        assertNull(RuntimeStartupFailure.persistentCause(first));
        var policy = new RuntimeRecoveryPolicy("boot");
        policy.startupRejected();
        assertFalse(policy.desiredRunning());
        assertFalse(policy.permitsRecovery());
        assertEquals(-1, policy.serviceRecreated(100));
    }
}
