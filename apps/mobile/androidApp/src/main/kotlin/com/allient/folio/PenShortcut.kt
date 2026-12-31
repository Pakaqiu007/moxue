package com.allient.folio

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Pure state machine for OPPO Pencil 2 F21 single/double-click disambiguation.
 * - When [doubleEnabled] is false, taps fire immediately (0ms).
 * - When [doubleEnabled] is true and [optimisticSingle] returns true (e.g. self-inverse
 *   [PenAwayAction.SwitchEraser]), tap 1 fires immediately (0ms) and a 2nd tap within [windowMs]
 *   rolls it back before dispatching [PenKey.F21DoubleClick].
 * - Otherwise, tap 1 waits [windowMs] (220ms) so non-reversible actions like page turn never fire
 *   before a double-click is ruled out.
 */
internal class PenShortcutState(
    val doubleEnabled: Boolean,
    private val windowMs: Long = PenShortcut.WINDOW_MS,
    private val optimisticSingle: () -> Boolean = { PenButtonPolicy.optimisticPrimary },
    private val rollbackSingle: (() -> Unit)? = null,
    private val schedule: (Long, Runnable) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    private val dispatch: (PenKey) -> Boolean,
) {
    private var pressedAt = -1L
    private var pressedDevice = 0
    private var firstUp = -1L
    private var firstDevice = 0
    private var optimisticActive = false
    private val single = Runnable {
        firstUp = -1L
        optimisticActive = false
        dispatch(PenKey.Primary)
    }
    private val expireOptimistic = Runnable {
        firstUp = -1L
        optimisticActive = false
    }

    fun cancel() {
        unschedule(single)
        unschedule(expireOptimistic)
        firstUp = -1L
        pressedAt = -1L
        optimisticActive = false
    }

    // The caller filters cancellations, long holds and presses already used by a stroke.
    fun onKey(
        action: Int,
        downTime: Long,
        eventTime: Long,
        deviceId: Int,
        repeatCount: Int,
        click: Boolean,
        fireOnDown: Boolean = false,
    ) {
        if (fireOnDown) {
            if (action == KeyEvent.ACTION_DOWN && repeatCount == 0 && click) {
                pressedAt = -1L
                onTap(eventTime, deviceId)
            }
            return
        }
        if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            pressedAt = downTime
            pressedDevice = deviceId
            return
        }
        if (action != KeyEvent.ACTION_UP || pressedAt != downTime || pressedDevice != deviceId) return
        pressedAt = -1L
        if (!click) return
        onTap(eventTime, deviceId)
    }

    private fun onTap(eventTime: Long, deviceId: Int) {
        if (!doubleEnabled) {
            dispatch(PenKey.Primary)
            return
        }
        if (firstUp >= 0) {
            unschedule(single)
            unschedule(expireOptimistic)
            if (firstDevice == deviceId && eventTime - firstUp in 0..windowMs) {
                val wasOptimistic = optimisticActive
                firstUp = -1L
                optimisticActive = false
                if (wasOptimistic) {
                    rollbackSingle?.invoke() ?: dispatch(PenKey.Primary)
                }
                dispatch(PenKey.F21DoubleClick)
                return
            }
            if (optimisticActive) {
                firstUp = -1L
                optimisticActive = false
            } else {
                single.run()
            }
        }
        firstDevice = deviceId
        firstUp = eventTime
        if (optimisticSingle()) {
            optimisticActive = true
            dispatch(PenKey.Primary)
            schedule(windowMs, expireOptimistic)
        } else {
            optimisticActive = false
            schedule(windowMs, single)
        }
    }
}

/** OPPO Pencil 2 sends a separate F21 down/up pair per click. Scoped to the current page. */
internal class PenShortcut private constructor(
    val doubleEnabled: Boolean,
    private val optimisticSingle: () -> Boolean,
    private val rollbackSingle: (() -> Unit)?,
    private val dispatch: (PenKey) -> Boolean,
) : (PenKey) -> Boolean {
    constructor(doubleEnabled: Boolean, dispatch: (PenKey) -> Boolean) :
        this(doubleEnabled, { PenButtonPolicy.optimisticPrimary }, null, dispatch)

    internal constructor(
        doubleEnabled: Boolean,
        optimisticSingle: Boolean,
        rollbackSingle: (() -> Unit)? = null,
        dispatch: (PenKey) -> Boolean,
    ) : this(doubleEnabled, { optimisticSingle }, rollbackSingle, dispatch)

    private val queue = Handler(Looper.getMainLooper())
    private val state = PenShortcutState(
        doubleEnabled = doubleEnabled,
        windowMs = WINDOW_MS,
        optimisticSingle = optimisticSingle,
        rollbackSingle = rollbackSingle,
        schedule = { delay, task -> queue.postDelayed(task, delay) },
        unschedule = { task -> queue.removeCallbacks(task) },
        dispatch = dispatch,
    )

    override fun invoke(key: PenKey) = dispatch(key)

    fun cancel() = state.cancel()

    // The caller filters cancellations, long holds and presses already used by a stroke.
    fun f21(event: KeyEvent, click: Boolean, fireOnDown: Boolean = false) =
        state.onKey(event.action, event.downTime, event.eventTime, event.deviceId, event.repeatCount, click, fireOnDown)

    companion object { const val WINDOW_MS = 220L }
}
