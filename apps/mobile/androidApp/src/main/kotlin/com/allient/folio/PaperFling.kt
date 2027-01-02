package com.allient.folio

import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.roundToInt

/** A single page has no parent scrollable. A fling only translates its paper, never the pager. */
internal class PaperFling(
    private val view: View,
    private val move: (Float, Float) -> Boolean,
    private val settled: () -> Unit,
) : Runnable {
    private val config = ViewConfiguration.get(view.context)
    private val scroller = OverScroller(view.context)
    private var tracker: VelocityTracker? = null
    private var lastMove = 0L
    private var x = 0
    private var y = 0
    private var running = false

    fun stop() {
        tracker?.recycle()
        tracker = null
        if (!running) return
        view.removeCallbacks(this)
        scroller.forceFinished(true)
        running = false
        settled()
    }

    fun sample(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.pointerCount != 1 ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) stop()
        if (event.pointerCount != 1 || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return
        if (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_DOWN) {
            val velocity = tracker ?: VelocityTracker.obtain().also { tracker = it }
            velocity.addMovement(event)
            lastMove = event.eventTime
        }
    }

    fun release(time: Long) {
        val velocity = tracker ?: return
        velocity.computeCurrentVelocity(1000)
        fun speed(v: Float) = releaseSpeed(v, lastMove, time, config.scaledMinimumFlingVelocity.toFloat(),
            config.scaledMaximumFlingVelocity.toFloat()).roundToInt()
        val vx = speed(velocity.xVelocity)
        val vy = speed(velocity.yVelocity)
        stop()
        if (!view.isAttachedToWindow || (vx == 0 && vy == 0)) return
        x = 0
        y = 0
        scroller.fling(0, 0, vx, vy, Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE)
        running = true
        view.postOnAnimation(this)
    }

    override fun run() {
        if (!scroller.computeScrollOffset()) { stop(); return }
        val dx = scroller.currX - x
        val dy = scroller.currY - y
        x = scroller.currX
        y = scroller.currY
        if ((dx != 0 || dy != 0) && !move(dx.toFloat(), dy.toFloat())) stop()
        else view.postOnAnimation(this)
    }
}
