package com.allient.folio

import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration

/** The native pan stays in Float coordinates and never asks the pager to turn. */
internal class PaperFling(
    private val view: View,
    private val move: (PaperMotion) -> Unit,
    private val settled: () -> Unit,
) : Choreographer.FrameCallback {
    private val config = ViewConfiguration.get(view.context)
    private val motion = PaperMotion(config.scaledMaximumFlingVelocity.toDouble())
    private val velocity = NavigationVelocity(config.scaledTouchSlop.toFloat())
    private val clock = Choreographer.getInstance()
    val active: Boolean get() = motion.running

    fun stop() {
        val running = motion.running
        motion.stop()
        velocity.reset()
        if (running) settle()
    }

    private fun settle() {
        clock.removeFrameCallback(this)
        settled()
    }

    fun sample(event: MotionEvent) {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_CANCEL || event.flags and MotionEvent.FLAG_CANCELED != 0 ||
            event.pointerCount > 2 || (0 until event.pointerCount).any { event.getToolType(it) != MotionEvent.TOOL_TYPE_FINGER }) {
            stop()
            velocity.cancel()
            return
        }
        if (action == MotionEvent.ACTION_DOWN) {
            val running = motion.running
            motion.down(event.eventTime, true)
            velocity.reset()
            if (running) settle()
        }
        if (event.pointerCount == 2) {
            if (action == MotionEvent.ACTION_POINTER_UP) {
                val other = 1 - event.actionIndex
                velocity.survivor(event.eventTime, event.getX(other), event.getY(other))
                return
            }
            val x = (event.x + event.getX(1)) * .5f
            val y = (event.y + event.getY(1)) * .5f
            if (action == MotionEvent.ACTION_POINTER_DOWN) velocity.join(event.eventTime, x, y)
            else if (action == MotionEvent.ACTION_MOVE) {
                for (i in 0 until event.historySize) velocity.add(event.getHistoricalEventTime(i),
                    (event.getHistoricalX(0, i) + event.getHistoricalX(1, i)) * .5f,
                    (event.getHistoricalY(0, i) + event.getHistoricalY(1, i)) * .5f)
                velocity.add(event.eventTime, x, y)
            }
            return
        }
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) return
        for (i in 0 until event.historySize) {
            velocity.add(event.getHistoricalEventTime(i), event.getHistoricalX(i), event.getHistoricalY(i))
        }
        velocity.add(event.eventTime, event.x, event.y)
    }

    fun release(time: Long) {
        if (!view.isAttachedToWindow) return
        val launch = velocity.estimate(time)
        velocity.reset()
        if (motion.start(launch, time, System.nanoTime())) clock.postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!motion.running) return
        if (motion.step(frameTimeNanos)) move(motion)
        if (motion.running) clock.postFrameCallback(this) else settle()
    }
}
