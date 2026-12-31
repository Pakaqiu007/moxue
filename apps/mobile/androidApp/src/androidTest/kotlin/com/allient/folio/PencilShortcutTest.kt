package com.allient.folio

import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PencilShortcutTest {
    private fun key(time: Long, up: Boolean, id: Int = 33, duration: Long = 45, flags: Int = 0, repeat: Int = 0) =
        KeyEvent(time, time + if (up) duration else 0, if (up) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN,
            334, repeat, 0, id, 0, flags, InputDevice.SOURCE_KEYBOARD)

    @Test fun f21PairsReachNotebookOnceWithoutPageTurn() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val seen = mutableListOf<PenAwayAction>()
            val settings = PenButtonSettings(f21DoubleClick = PenAwayAction.Lasso)
            scenario.onActivity { activity ->
                val old = PenAwayKeys.handler
                val oldHoldPrimary = PenButtonPolicy.holdPrimary
                val oldOptimistic = PenButtonPolicy.optimisticPrimary
                val handler = PenShortcut(true, optimisticSingle = false) { seen += settings.awayAction(it); true }
                try {
                    PenButtonPolicy.holdPrimary = true
                    PenButtonPolicy.optimisticPrimary = false
                    PenAwayKeys.handler = handler
                    for (t in listOf(30000L, 30210L)) {
                        activity.dispatchKeyEvent(key(t,false))
                        activity.dispatchKeyEvent(key(t,true))
                    }
                    assertEquals(listOf(PenAwayAction.Lasso),seen)
                } finally {
                    PenAwayKeys.handler = old
                    PenButtonPolicy.holdPrimary = oldHoldPrimary
                    PenButtonPolicy.optimisticPrimary = oldOptimistic
                }
            }
            Thread.sleep(PenShortcut.WINDOW_MS + 150)
            scenario.onActivity { assertEquals(listOf(PenAwayAction.Lasso),seen) }
        }
    }

    @Test fun holdCancelRepeatAndUnmatchedUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val seen = mutableListOf<PenKey>()
        inst.runOnMainSync {
            val target = PenShortcut(true, optimisticSingle = false) { seen += it; true }
            fun send(e:KeyEvent) { handlePenAwayKey(e, { true }, target) }
            send(key(40000,true))
            send(key(41000,false)); send(key(41000,true,duration=500))
            send(key(42000,false)); send(key(42000,true,flags=KeyEvent.FLAG_CANCELED))
            send(key(43000,false)); send(key(43000,false,repeat=1)); send(key(43000,true))
            send(key(43000,true))
            assertEquals(emptyList<PenKey>(),seen)
        }
        Thread.sleep(PenShortcut.WINDOW_MS + 150)
        inst.runOnMainSync { assertEquals(listOf(PenKey.Primary),seen) }
    }

    @Test fun timeoutDeviceBoundaryAndDisposal() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val seen = mutableListOf<PenKey>()
        inst.runOnMainSync {
            val target = PenShortcut(true, optimisticSingle = false) { seen += it; true }
            fun press(t: Long, id: Int) {
                handlePenAwayKey(key(t,false,id), { true }, target)
                handlePenAwayKey(key(t,true,id), { true }, target)
            }
            press(50000,33); press(50500,33); press(50600,34)
            target.cancel()
        }
        Thread.sleep(PenShortcut.WINDOW_MS + 150)
        inst.runOnMainSync { assertEquals(listOf(PenKey.Primary,PenKey.Primary),seen) }
    }

    @Test fun settingsPersistAndDisabledShortcutStaysImmediate() {
        val prefs = InstrumentationRegistry.getInstrumentation().context.getSharedPreferences("pencil-test",0)
        try {
            val defaults = PenButtonSettings.read(prefs)
            assertEquals(PenAwayAction.None, defaults.f21DoubleClick)
            val changed = defaults.copy(f21DoubleClick=PenAwayAction.Undo)
            changed.save(prefs)
            assertEquals(changed,PenButtonSettings.read(prefs))
            val seen = mutableListOf<PenKey>()
            val target = PenShortcut(false) { seen += it; true }
            handlePenAwayKey(key(60000,false), { true }, target)
            handlePenAwayKey(key(60000,true), { true }, target)
            assertEquals(listOf(PenKey.Primary),seen)
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun optimisticSingleSwitchFiresImmediatelyAndRollsBackOnDoubleTap() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val seen = mutableListOf<PenKey>()
        inst.runOnMainSync {
            val target = PenShortcut(true, optimisticSingle = true) { seen += it; true }
            handlePenAwayKey(key(70000, false), { false }, target)
            assertEquals("Single click fires on ACTION_DOWN with 0ms delay when hold is None", listOf(PenKey.Primary), seen)
            handlePenAwayKey(key(70000, true), { false }, target)
            assertEquals(listOf(PenKey.Primary), seen)
            handlePenAwayKey(key(70150, false), { false }, target)
            assertEquals("Second tap rolls back optimistic Primary and dispatches F21DoubleClick",
                listOf(PenKey.Primary, PenKey.Primary, PenKey.F21DoubleClick), seen)
            target.cancel()
        }
    }
}
