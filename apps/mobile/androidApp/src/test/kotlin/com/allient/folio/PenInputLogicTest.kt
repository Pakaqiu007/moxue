package com.allient.folio

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for fast stylus button switching and light/zero-pressure first-stroke acceptance. */
class PenInputLogicTest {

    @Test fun defaultPressureProfilesAllowLightFirstStroke() {
        val soft = pressureProfiles.first { it.name == "Soft" }
        val balanced = pressureProfiles.first { it.name == "Balanced" }
        val firm = pressureProfiles.first { it.name == "Firm" }
        assertEquals(0f, soft.threshold, 0f)
        assertTrue("Balanced default should be <= 0.03f, was ${balanced.threshold}", balanced.threshold in 0.01f..0.03f)
        assertTrue(firm.threshold > balanced.threshold)
    }

    @Test fun zeroPressureWakingStylusPassesFilterThroughWholeFirstStroke() {
        val filter = PenPressureFilterState()
        for (threshold in listOf(0f, 0.02f, 0.08f, 0.16f)) {
            assertEquals("threshold=$threshold", PenFilterDecision.Pass, filter.onDown(0f, threshold))
            assertTrue(filter.engaged)
            assertTrue(filter.zeroPressureGesture)
            assertEquals(PenFilterDecision.Pass, filter.onMove(0f, threshold))
            assertEquals(PenFilterDecision.Pass, filter.onMove(0.01f, threshold))
            assertFalse("Positive pressure ends zero-pressure mode", filter.zeroPressureGesture)
            assertEquals(PenFilterDecision.Pass, filter.onUpOrCancel())
            assertFalse(filter.engaged)
        }
    }

    @Test fun lightPositivePressureBelowFirmThresholdStillWaitsForFirmContact() {
        val filter = PenPressureFilterState()
        assertEquals(PenFilterDecision.Drop, filter.onDown(0.05f, 0.16f))
        assertFalse(filter.engaged)
        assertEquals(PenFilterDecision.Drop, filter.onMove(0.06f, 0.16f))
        assertEquals(PenFilterDecision.SynthesizeDown, filter.onMove(0.25f, 0.16f))
        assertTrue(filter.engaged)
        assertEquals(PenFilterDecision.Pass, filter.onMove(0.30f, 0.16f))
        assertEquals(PenFilterDecision.Pass, filter.onUpOrCancel())
        assertEquals(PenFilterDecision.Drop, filter.onDown(0.05f, 0.16f))
        assertEquals(PenFilterDecision.Drop, filter.onUpOrCancel())
    }

    @Test fun zeroThresholdAcceptsAllFiniteNonNegativePressuresAndRejectsInvalid() {
        val filter = PenPressureFilterState()
        assertEquals(PenFilterDecision.Pass, filter.onDown(0f, 0f))
        assertEquals(PenFilterDecision.Pass, filter.onUpOrCancel())
        assertEquals(PenFilterDecision.Pass, filter.onDown(0.001f, 0f))
        assertEquals(PenFilterDecision.Pass, filter.onUpOrCancel())
        assertEquals(PenFilterDecision.Drop, filter.onDown(Float.NaN, 0f))
        assertEquals(PenFilterDecision.Drop, filter.onDown(-0.1f, 0f))
    }

    @Test fun midStrokeZeroPressureStillBreaksOnceRealPressureIsActive() {
        assertTrue(isFirmStylusContact(0f, 0.1f, isDown = true, zeroPressureGesture = false))
        assertTrue(isFirmStylusContact(0f, 0.1f, isDown = false, zeroPressureGesture = true))
        assertFalse(isFirmStylusContact(0f, 0.1f, isDown = false, zeroPressureGesture = false))
        assertFalse(isFirmStylusContact(0.02f, 0.1f, isDown = false, zeroPressureGesture = false))
        assertTrue(isFirmStylusContact(0.05f, 0.02f, isDown = false, zeroPressureGesture = false))
        assertFalse(isFirmStylusContact(Float.NaN, 0.02f, isDown = true, zeroPressureGesture = true))
    }

    private class FakeScheduler {
        var scheduledDelay: Long? = null
        val tasks = linkedMapOf<Runnable, Long>()
        fun schedule(delay: Long, task: Runnable) {
            scheduledDelay = delay
            tasks[task] = delay
        }
        fun unschedule(task: Runnable) {
            tasks.remove(task)
        }
        fun runAll() {
            val copy = tasks.keys.toList()
            tasks.clear()
            copy.forEach { it.run() }
        }
    }

    @Test fun f21DisabledDoubleClickFiresImmediatelyWithZeroDelay() {
        val scheduler = FakeScheduler()
        val seen = mutableListOf<PenKey>()
        val machine = PenShortcutState(
            doubleEnabled = false,
            schedule = scheduler::schedule,
            unschedule = scheduler::unschedule,
            dispatch = { seen += it; true },
        )
        // When hold is enabled: fires on UP with 0ms timer.
        machine.onKey(KeyEvent.ACTION_DOWN, 1000, 1000, 33, 0, click = false, fireOnDown = false)
        assertEquals(emptyList<PenKey>(), seen)
        machine.onKey(KeyEvent.ACTION_UP, 1000, 1045, 33, 0, click = true, fireOnDown = false)
        assertEquals(listOf(PenKey.Primary), seen)
        assertTrue(scheduler.tasks.isEmpty())

        // When hold is None: fires immediately on ACTION_DOWN with 0ms timer, UP does not double-fire.
        machine.onKey(KeyEvent.ACTION_DOWN, 2000, 2000, 33, 0, click = true, fireOnDown = true)
        assertEquals(listOf(PenKey.Primary, PenKey.Primary), seen)
        machine.onKey(KeyEvent.ACTION_UP, 2000, 2045, 33, 0, click = false, fireOnDown = true)
        assertEquals(listOf(PenKey.Primary, PenKey.Primary), seen)
        assertTrue(scheduler.tasks.isEmpty())
    }

    @Test fun f21OptimisticSwitchFiresImmediatelyAndRollsBackOnDoubleClick() {
        val scheduler = FakeScheduler()
        val events = mutableListOf<String>()
        val machine = PenShortcutState(
            doubleEnabled = true,
            optimisticSingle = { true },
            rollbackSingle = { events += "rollback" },
            schedule = scheduler::schedule,
            unschedule = scheduler::unschedule,
            dispatch = { events += it.name; true },
        )
        // Single click: fires immediately with 0ms latency; expiry does not fire a second time.
        machine.onKey(KeyEvent.ACTION_DOWN, 1000, 1000, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 1000, 1040, 33, 0, click = true)
        assertEquals(listOf("Primary"), events)
        assertEquals(PenShortcut.WINDOW_MS, scheduler.scheduledDelay)
        scheduler.runAll()
        assertEquals(listOf("Primary"), events)

        // Double click within window: optimistic Primary -> rollback -> F21DoubleClick.
        events.clear()
        machine.onKey(KeyEvent.ACTION_DOWN, 2000, 2000, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 2000, 2040, 33, 0, click = true)
        assertEquals(listOf("Primary"), events)
        machine.onKey(KeyEvent.ACTION_DOWN, 2190, 2190, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 2190, 2230, 33, 0, click = true)
        assertEquals(listOf("Primary", "rollback", "F21DoubleClick"), events)
        assertTrue(scheduler.tasks.isEmpty())

        // Different device within window: never re-fires tap 1, fires tap 2 immediately.
        events.clear()
        machine.onKey(KeyEvent.ACTION_DOWN, 3000, 3000, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 3000, 3040, 33, 0, click = true)
        machine.onKey(KeyEvent.ACTION_DOWN, 3100, 3100, 34, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 3100, 3140, 34, 0, click = true)
        assertEquals(listOf("Primary", "Primary"), events)
    }

    @Test fun f21NonOptimisticDoubleClickUsesReducedWindowWithoutLeakingSingleClick() {
        assertEquals(220L, PenShortcut.WINDOW_MS)
        val scheduler = FakeScheduler()
        val seen = mutableListOf<PenKey>()
        val machine = PenShortcutState(
            doubleEnabled = true,
            optimisticSingle = { false },
            schedule = scheduler::schedule,
            unschedule = scheduler::unschedule,
            dispatch = { seen += it; true },
        )
        // Double click at 210ms gap (matches PencilShortcutTest & DualPenTest): only F21DoubleClick fires.
        machine.onKey(KeyEvent.ACTION_DOWN, 30000, 30000, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 30000, 30045, 33, 0, click = true)
        assertEquals(emptyList<PenKey>(), seen)
        assertEquals(220L, scheduler.scheduledDelay)
        machine.onKey(KeyEvent.ACTION_DOWN, 30210, 30210, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 30210, 30255, 33, 0, click = true)
        assertEquals(listOf(PenKey.F21DoubleClick), seen)
        assertTrue(scheduler.tasks.isEmpty())

        // Single click fires when reduced window expires.
        seen.clear()
        machine.onKey(KeyEvent.ACTION_DOWN, 40000, 40000, 33, 0, click = false)
        machine.onKey(KeyEvent.ACTION_UP, 40000, 40045, 33, 0, click = true)
        assertEquals(emptyList<PenKey>(), seen)
        scheduler.runAll()
        assertEquals(listOf(PenKey.Primary), seen)
    }

    @Test fun penButtonTrackerFiresOnPressWhenHoldIsNoneAndKeepsReleaseBehaviorWhenHoldEnabled() {
        val tracker = PenButtonTracker()
        val noHold = PenButtonSettings(
            primaryClick = PenClickAction.SwitchEraser,
            secondaryClick = PenClickAction.Undo,
            hold = PenHoldAction.None,
            secondaryHold = PenHoldAction.None,
        )
        assertEquals(PenClickAction.SwitchEraser, tracker.updateButtons(MotionEvent.BUTTON_STYLUS_PRIMARY, 1000, noHold))
        assertNull("Release must not double-fire", tracker.updateButtons(0, 1080, noHold))

        val mixed = PenButtonSettings(
            primaryClick = PenClickAction.SwitchEraser,
            secondaryClick = PenClickAction.Redo,
            hold = PenHoldAction.Erase,
            secondaryHold = PenHoldAction.None,
        )
        assertNull("Hold-enabled primary still waits for release", tracker.updateButtons(MotionEvent.BUTTON_STYLUS_PRIMARY, 2000, mixed))
        assertEquals(PenClickAction.SwitchEraser, tracker.updateButtons(0, 2100, mixed))
        assertEquals("No-hold secondary fires immediately on press", PenClickAction.Redo, tracker.updateButtons(MotionEvent.BUTTON_STYLUS_SECONDARY, 3000, mixed))
        assertNull(tracker.updateButtons(0, 3100, mixed))
    }

    @Test fun penKeyShouldFireActsOnDownWhenNotHoldableAndOnUpWhenHoldable() {
        assertTrue(penKeyShouldFire(KeyEvent.ACTION_DOWN, 0, canceled = false, vendorKey = false, holdable = false, 1000, 1000, 1000, -1))
        assertFalse(penKeyShouldFire(KeyEvent.ACTION_DOWN, 1, canceled = false, vendorKey = false, holdable = false, 1000, 1050, 1000, -1))
        assertFalse(penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = false, vendorKey = false, holdable = false, 1000, 1080, 1000, -1))
        assertTrue("Swallowed down still fires on release", penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = false, vendorKey = false, holdable = false, 2000, 2000, 1000, -1))

        assertFalse(penKeyShouldFire(KeyEvent.ACTION_DOWN, 0, canceled = false, vendorKey = false, holdable = true, 3000, 3000, 3000, -1))
        assertTrue(penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = false, vendorKey = false, holdable = true, 3000, 3120, 3000, -1))
        assertFalse(penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = false, vendorKey = false, holdable = true, 3000, 3500, 3000, -1))
        assertFalse(penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = false, vendorKey = false, holdable = true, 3000, 3120, 3000, 3000))
        assertFalse(penKeyShouldFire(KeyEvent.ACTION_UP, 0, canceled = true, vendorKey = false, holdable = true, 3000, 3120, 3000, -1))
    }

    @Test fun penButtonPolicyTracksHoldAndOptimisticSwitchIndependentlyOfHuaweiDoubleTap() {
        val defaults = PenButtonSettings()
        try {
            PenButtonPolicy.sync(defaults)
            assertTrue(PenButtonPolicy.holdEnabled(PenKey.Primary))
            assertTrue(PenButtonPolicy.holdEnabled(PenKey.Secondary))
            assertFalse(PenButtonPolicy.optimisticPrimary)
            assertEquals(PenAwayAction.SwitchEraser, defaults.awayDoubleTap)
            assertEquals(PenAwayAction.None, defaults.f21DoubleClick)

            val custom = PenButtonSettings(
                hold = PenHoldAction.None,
                secondaryHold = PenHoldAction.Pan,
                awayPrimary = PenAwayAction.SwitchEraser,
                awayDoubleTap = PenAwayAction.Undo,
                f21DoubleClick = PenAwayAction.Lasso,
            )
            PenButtonPolicy.sync(custom)
            assertFalse(PenButtonPolicy.holdEnabled(PenKey.Primary))
            assertTrue(PenButtonPolicy.holdEnabled(PenKey.Secondary))
            assertTrue(PenButtonPolicy.optimisticPrimary)
            assertEquals(PenAwayAction.Undo, custom.awayAction(PenKey.DoubleTap))
            assertEquals(PenAwayAction.Lasso, custom.awayAction(PenKey.F21DoubleClick))
        } finally {
            PenButtonPolicy.sync(defaults)
        }
    }
}
