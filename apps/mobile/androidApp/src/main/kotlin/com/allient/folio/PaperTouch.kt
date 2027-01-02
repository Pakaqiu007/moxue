package com.allient.folio

import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Passive until a stationary hold or a down on an existing selection. The list keeps all
 * the events it needs for a fling or pinch. Dragging never switches the notebook's tool. */
internal class PaperTouch(private val view: InkCanvasView, private val hold: (Offset) -> Boolean) {
    private val slop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    private var start = Offset.Zero
    private var pageStart = Offset.Zero
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var pending = false
    private var moved = false
    private var menu: PopupWindow? = null
    private val timer = Runnable { fire() }
    var grabbed = false
        private set
    val tracking get() = pending || grabbed || menu != null
    private var action: CanvasAction? = null

    fun cancel() {
        if (pending) view.removeCallbacks(timer)
        pending = false
        grabbed = false
        action = null
        menu?.dismiss()
        menu = null
    }

    fun begin(event: MotionEvent, selected: Boolean, button: CanvasAction?) {
        start = Offset(event.x, event.y)
        pageStart = view.paperPosition(start.x, start.y)
        pointer = event.getPointerId(0)
        moved = false
        action = button
        if (selected) grab()
        else {
            pending = true
            view.postDelayed(timer, ViewConfiguration.getLongPressTimeout().toLong())
        }
    }

    private fun grab() {
        grabbed = true
        view.penState?.grabbed = true
        view.parent?.requestDisallowInterceptTouchEvent(true)
    }

    /** Also used by tests with an unattached view, where View.postDelayed doesn't run. */
    fun fire() {
        if (!pending) return
        pending = false
        view.removeCallbacks(timer)
        if (hold(pageStart)) {
            grab()
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        }
    }

    fun observe(event: MotionEvent, pen: Boolean, rollback: () -> Unit) {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_CANCEL ||
            pen || event.pointerCount != 1 || event.getPointerId(0) != pointer ||
            event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || event.flags and MotionEvent.FLAG_CANCELED != 0) {
            val undo = grabbed
            cancel()
            if (undo) rollback()
            return
        }
        fun away(x: Float, y: Float) = hypot(x - start.x, y - start.y) > slop
        if (!moved && (away(event.x, event.y) || (0 until event.historySize).any {
                away(event.getHistoricalX(it), event.getHistoricalY(it))
            })) moved = true
        if (pending && (moved || event.actionMasked == MotionEvent.ACTION_UP)) cancel()
    }

    fun handle(event: MotionEvent, move: () -> Unit, release: (CanvasAction?) -> Unit): Boolean {
        if (!grabbed) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (moved && action == null && menu == null) move()
            MotionEvent.ACTION_UP -> {
                grabbed = false
                release(action.takeUnless { moved })
                action = null
            }
        }
        return true
    }

    var onPaste: ((Offset, Boolean) -> Unit)? = null
    var secondary = false
    var activePage = false
    var onFocus: (() -> Unit)? = null

    /** No ClipDescription or ClipData access here. Even the empty-state check waits for a click. */
    fun showPaste(point: Offset) {
        if (!view.isAttachedToWindow) return
        val shown = Rect()
        if (!view.getLocalVisibleRect(shown)) return
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val gap = view.dp(12f).roundToInt()
        val panel = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        val popup = PopupWindow(panel, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, false)
        popup.isOutsideTouchable = true
        popup.elevation = view.dp(6f)
        popup.setBackgroundDrawable(GradientDrawable().apply {
            setColor(FolioColors.Surface.toArgb())
            cornerRadius = view.dp(12f)
            setStroke(1, FolioColors.Line.toArgb())
        })
        fun entry(label: String, run: () -> Unit) {
            panel.addView(TextView(view.context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(FolioColors.Ink.toArgb())
                textSize = 15f
                minHeight = view.dp(46f).roundToInt()
                setPadding(gap * 2, gap / 2, gap * 2, gap / 2)
                setOnClickListener { popup.dismiss(); run() }
            })
        }
        entry("粘贴") { onPaste?.invoke(point, false) }
        if (view.canPaste) entry("从系统粘贴") { onPaste?.invoke(point, true) }
        if (view.infiniteCanvas && !secondary) entry("添加图钉") { view.onAddPin(point) }
        panel.measure(View.MeasureSpec.makeMeasureSpec(shown.width(), View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val w = panel.measuredWidth
        val h = panel.measuredHeight
        popup.width = w
        val x = (start.x.roundToInt() - w / 2).coerceIn(shown.left, maxOf(shown.left, shown.right - w))
        val above = start.y.roundToInt() - h - gap
        val y = (if (above >= shown.top) above else start.y.roundToInt() + gap)
            .coerceIn(shown.top, maxOf(shown.top, shown.bottom - h))
        menu = popup
        popup.setOnDismissListener { if (menu === popup) menu = null }
        popup.showAtLocation(view, Gravity.LEFT or Gravity.TOP, x + location[0], y + location[1])
    }
}

/** Use the visible part of this page, including the list clip. Draw and hit-test exactly these
 * same rectangles. Wrap the bar on a narrow split rather than clipping its final actions. */
internal fun InkCanvasView.objectButtons(box: RectF, count: Int, panX: Float, panY: Float): List<RectF> {
    val visible = Rect()
    if (!getLocalVisibleRect(visible)) visible.set(0, 0, width, height)
    if (box.right * zoom + panX < visible.left || box.left * zoom + panX > visible.right ||
        box.bottom * zoom + panY < visible.top || box.top * zoom + panY > visible.bottom) return emptyList()
    val d = dp(1f) / zoom
    val gap = 2f * d
    val left = (visible.left - panX) / zoom + 6f * d
    val top = (visible.top - panY) / zoom + 6f * d
    val w = (visible.width() / zoom - 12f * d).coerceAtLeast(d)
    val h = (visible.height() / zoom - 12f * d).coerceAtLeast(d)
    val columns = ((w + gap) / (36f * d)).toInt().coerceIn(1, count)
    val rows = (count + columns - 1) / columns
    val size = minOf(40f * d, (w + gap) / columns - gap, (h + gap) / rows - gap).coerceAtLeast(d)
    val totalW = (size + gap) * columns - gap
    val totalH = (size + gap) * rows - gap
    val x = (box.centerX() - totalW / 2).coerceIn(left, left + (w - totalW).coerceAtLeast(0f))
    val below = box.bottom + 18f * d
    val above = box.top - 60f * d - totalH
    val y = (if (below + totalH <= top + h || (above < top && top + h - box.bottom >= box.top - top)) below else above)
        .coerceIn(top, top + (h - totalH).coerceAtLeast(0f))
    return List(count) {
        val l = x + (it % columns) * (size + gap)
        val t = y + (it / columns) * (size + gap)
        RectF(l, t, l + size, t + size)
    }
}
