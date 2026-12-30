package com.allient.folio

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** OPPO Pencil 2 sends a separate F21 down/up pair per click. Scoped to the current page. */
internal class PenShortcut(
    val doubleEnabled: Boolean,
    private val dispatch: (PenKey) -> Boolean,
) : (PenKey) -> Boolean {
    private val queue = Handler(Looper.getMainLooper())
    private var pressedAt = -1L
    private var pressedDevice = 0
    private var firstUp = -1L
    private var firstDevice = 0
    private val single = Runnable {
        firstUp = -1L
        dispatch(PenKey.Primary)
    }

    override fun invoke(key: PenKey) = dispatch(key)

    fun cancel() {
        queue.removeCallbacks(single)
        firstUp = -1L
        pressedAt = -1L
    }

    // The caller filters cancellations, long holds and presses already used by a stroke.
    fun f21(event: KeyEvent, click: Boolean) {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            pressedAt = event.downTime
            pressedDevice = event.deviceId
            return
        }
        if (event.action != KeyEvent.ACTION_UP || pressedAt != event.downTime || pressedDevice != event.deviceId) return
        pressedAt = -1L
        if (!click) return
        if (firstUp >= 0) {
            queue.removeCallbacks(single)
            if (firstDevice == event.deviceId && event.eventTime - firstUp in 0..WINDOW_MS) {
                firstUp = -1L
                dispatch(PenKey.F21DoubleClick)
                return
            }
            single.run()
        }
        firstDevice = event.deviceId
        firstUp = event.eventTime
        queue.postDelayed(single, WINDOW_MS)
    }

    companion object { const val WINDOW_MS = 350L }
}
