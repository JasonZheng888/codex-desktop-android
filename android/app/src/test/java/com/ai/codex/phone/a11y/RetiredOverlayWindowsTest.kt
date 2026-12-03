package com.ai.codex.phone.a11y

import org.junit.Assert.*
import org.junit.Test

class RetiredOverlayWindowsTest {
    private class Fixture(capacity: Int = 32) {
        var now = 1_000L
        val retired = RetiredOverlayWindows({ now }, capacity = capacity)
        fun removed(id: Int, eventTime: Long = now) = retired.matchesRemoval(id,
            RetiredOverlayWindows.WINDOWS_CHANGED, RetiredOverlayWindows.REMOVED, eventTime)
    }

    @Test fun delayedConfirmationRemovalPreservesTheAlreadyAcceptedScreenshot() {
        val f = Fixture()
        val image = MainVisualState(Any()) {}
        image.observed(24685, "com.tencent.mm"); image.publish("s1")
        image.candidate("s1", image.transitions()); image.accept("s1")
        // The root has gone by delivery time, but its ID was captured before removal.
        f.retired.remember(24692)
        f.now += 75
        if (!f.removed(24692, f.now - 25)) image.windowChanged()
        assertTrue(image.imageAccepted("s1"))
        assertTrue(image.consume("s1"))
    }

    @Test fun anExternalWindowRemovalStillRetiresTheScreenshot() {
        val f = Fixture()
        val image = MainVisualState(Any()) {}
        image.observed(24685, "com.tencent.mm"); image.publish("s1")
        image.candidate("s1", image.transitions()); image.accept("s1")
        f.retired.remember(24692)
        f.now += 75
        if (!f.removed(24693)) image.windowChanged()
        assertFalse(image.imageAccepted("s1"))
        assertFalse(image.consume("s1"))
    }

    @Test fun aLateOwnRemovalCannotReviveAnImageInvalidatedByAnExternalWindow() {
        val f = Fixture()
        val image = MainVisualState(Any()) {}
        image.observed(24685, "com.tencent.mm"); image.publish("s1")
        image.candidate("s1", image.transitions()); image.accept("s1")
        f.retired.remember(24692)
        f.now += 25
        if (!f.retired.matchesRemoval(24694, RetiredOverlayWindows.WINDOWS_CHANGED,
                RetiredOverlayWindows.ADDED, f.now)) image.windowChanged()
        f.now += 50
        assertTrue(f.removed(24692))
        assertFalse(image.imageAccepted("s1"))
        assertFalse(image.consume("s1"))
    }

    @Test fun onlyAnExactRemovalMaskCanUseRetiredOwnership() {
        val f = Fixture()
        f.retired.remember(24692)
        for ((type, changes) in listOf(32 to 0, 32 to 2, 4194304 to 0, 4194304 to 8, 4194304 to 10)) {
            assertFalse(f.retired.matchesRemoval(24692, type, changes, f.now))
        }
        assertTrue(f.removed(24692))
    }

    @Test fun aWindowAddedEventRevokesEvidenceBeforeAnIdCanBeReused() {
        for (mask in listOf(RetiredOverlayWindows.ADDED, RetiredOverlayWindows.ADDED or RetiredOverlayWindows.REMOVED)) {
            val f = Fixture()
            f.retired.remember(24692)
            f.now++
            assertFalse(f.retired.matchesRemoval(24692, RetiredOverlayWindows.WINDOWS_CHANGED, mask, f.now))
            assertFalse(f.removed(24692))
        }
    }

    @Test fun evenAnAmbiguousBackdatedAddedEventRevokesEvidence() {
        val f = Fixture()
        f.retired.remember(24692)
        f.now++
        assertFalse(f.retired.matchesRemoval(24692, RetiredOverlayWindows.WINDOWS_CHANGED,
            RetiredOverlayWindows.ADDED, 999L))
        assertFalse(f.removed(24692))
    }

    @Test fun duplicateRemovalsMatchButNeverRenewTheFiveSecondDeadline() {
        val f = Fixture()
        f.retired.remember(24692)
        f.now = 1_075L; assertTrue(f.removed(24692))
        f.now = 5_999L; assertTrue(f.removed(24692))
        f.now = 6_000L; assertFalse(f.removed(24692))
    }

    @Test fun backdatedAndFutureEventTimesCannotClaimRetiredOwnership() {
        val f = Fixture()
        f.retired.remember(24692)
        f.now = 1_075L
        assertFalse(f.removed(24692, 999L))
        assertFalse(f.removed(24692, 1_076L))
        assertTrue(f.removed(24692, 1_000L))
    }

    @Test fun boundedFifoOnlyRetainsRecentVerifiedRemovals() {
        val f = Fixture(capacity = 2)
        f.retired.remember(1); f.now++; f.retired.remember(2)
        f.now++; f.retired.remember(1) // A newly verified removal renews the FIFO position.
        f.now++; f.retired.remember(3)
        assertFalse(f.removed(2))
        assertTrue(f.removed(1)); assertTrue(f.removed(3))
    }

    @Test fun unknownIdsAndClearedOrReboundServicesCannotInheritOwnership() {
        val f = Fixture()
        f.retired.remember(-1); f.retired.remember(0); f.retired.remember(24692)
        assertFalse(f.removed(-1)); assertFalse(f.removed(42)); assertTrue(f.removed(0))
        f.retired.clear()
        assertFalse(f.removed(24692))
        assertFalse(RetiredOverlayWindows({ f.now }).matchesRemoval(24692,
            RetiredOverlayWindows.WINDOWS_CHANGED, RetiredOverlayWindows.REMOVED, f.now))
    }

    @Test fun clockRollbackRevokesTheOldUptimeDomain() {
        val f = Fixture()
        f.retired.remember(24692)
        f.now = 500L
        assertFalse(f.removed(24692))
        f.now = 1_100L
        assertFalse(f.removed(24692))
        f.retired.remember(24693)
        assertTrue(f.removed(24693))
    }
}
