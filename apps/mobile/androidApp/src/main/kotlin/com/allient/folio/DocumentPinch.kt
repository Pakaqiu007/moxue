package com.allient.folio

import android.content.SharedPreferences
import android.os.Build
import android.view.MotionEvent
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * The lazy list must fill the *new* viewport, particularly when zooming out. Resize its slots,
 * keeping each AndroidView at its committed size until release. The layer scales vertically and
 * the native canvas projects horizontally so previously clipped paper can enter from either side.
 * No window-sized screenshot, AndroidView resize or PDF render request for each pinch step.
 */
internal class DocumentPreview {
    // Only the item measure pass observes this value. Horizontal movement never invalidates layout.
    var zoom by mutableFloatStateOf(0f)
        private set
    var left = 0f
        private set
    var gliding = false
        private set
    private val views = WeakHashMap<View, Unit>()
    fun attach(view: View) { views[view] = Unit }
    private val beforePinch = WeakHashMap<View, Int>()
    fun detach(view: View) { views.remove(view); beforePinch.remove(view) }
    fun topBeforePinch(view: View): Int? = beforePinch[view]
    private fun redraw() { for (view in views.keys) if (view.isAttachedToWindow) view.invalidate() }

    fun setGliding(active: Boolean) {
        if (gliding == active) return
        gliding = active
        if (!active) {
            for (view in views.keys) {
                if (view is InkCanvasView && view.isAttachedToWindow) view.onDocumentGlideSettled()
            }
        }
    }

    fun pdfReach(scale: Float, fallback: Float): Float {
        var largest = -1f
        for (v in views.keys) if (v is PdfPageReaderView && v.isAttachedToWindow && v.width > 0)
            largest = maxOf(largest, v.horizontalReach(scale))
        return if (largest < 0f) fallback else largest
    }

    private var anchor: SheetAnchor? = null
    private var originalZoom = 1f
    private var focus = 0f
    private var projectedLeft = 0f
    private var wasExpanding = false
    private var lastLayout: Any? = null
    private var lastIndex = -1
    private var lastOffset = 0
    private var lastHeight = 0
    var residualY by mutableFloatStateOf(0f)
        private set

    fun move(
        list: LazyListState, currentZoom: Float, currentLeft: Float, target: Float,
        from: Offset, to: Offset, bound: (Float, Float) -> Float,
    ) {
        val previous = zoom.takeIf { it > 0f } ?: currentZoom
        val factor = target / previous
        // A page that fits the viewport is forced to centre (X) or top (Y).
        // While enlarging it, keep projecting the ORIGINAL pinch point from
        // under the fingers. Feeding each forced position back into the next
        // frame makes the user's point slip even after the page fills the view.
        val growing = target > previous
        val origin = when {
            zoom == 0f -> currentLeft
            growing && wasExpanding -> projectedLeft
            else -> left
        }
        projectedLeft = projectAxis(origin, from.x, to.x, factor)
        val nextLeft = bound(projectedLeft, target)
        if (zoom == 0f && target == currentZoom && nextLeft == currentLeft) return
        if (anchor == null && target != currentZoom) {
            val items = list.layoutInfo.visibleItemsInfo
            val item = items.firstOrNull { from.y < it.offset + it.size } ?: items.lastOrNull() ?: return
            // The AndroidViews stay at their committed size during a preview. Save
            // their original screen origin once, before remeasuring the list slots.
            beforePinch.clear()
            val screen = IntArray(2)
            for (view in views.keys) if (view.isAttachedToWindow) {
                view.getLocationOnScreen(screen)
                beforePinch[view] = screen[1]
            }
            anchor = SheetAnchor(item.index, item.offset, item.size, from.y)
            originalZoom = currentZoom
            focus = from.y
        }
        val point = anchor
        if (point != null && (target != previous || from.y != to.y)) {
            // A zoom out near either end can be clamped by the list. Rebase on the actual
            // measured position once, so reversing direction does not have to undo invisible travel.
            val measured = list.layoutInfo
            if ((!growing || !wasExpanding) && measured !== lastLayout &&
                (!list.canScrollBackward || !list.canScrollForward)) {
                val item = measured.visibleItemsInfo.firstOrNull { it.index == point.index }
                if (item != null && kotlin.math.abs(item.size - point.size * previous / originalZoom) < 1.5f) {
                    val actual = item.offset + (point.focus - point.top) / point.size.coerceAtLeast(1) * item.size
                    if (kotlin.math.abs(actual - focus) > 1f) focus = actual
                }
            }
            lastLayout = measured
            focus = projectAxis(focus, from.y, to.y, factor)
            val height = (point.size * (target / originalZoom)).roundToInt().coerceAtLeast(1)
            val precise = (point.focus - point.top) / point.size.coerceAtLeast(1) * height - focus
            val offset = precise.roundToInt()
            // Placement alone handles the fractional part. Never feed rounded Y back into focus.
            residualY = if (list.canScrollBackward && list.canScrollForward) offset - precise else 0f
            if (point.index != lastIndex || offset != lastOffset || height != lastHeight) {
                lastIndex = point.index
                lastOffset = offset
                lastHeight = height
                list.requestScrollToItem(point.index, offset)
            }
        }
        wasExpanding = growing
        if (zoom != target || left != nextLeft) {
            left = nextLeft
            zoom = target
            redraw()
        }
    }

    val scaling get() = anchor != null

    // Only the left edge changes during a glide. Keep it off the Compose
    // measure path. Newly attached pages also read this projection on draw.
    fun glide(scale: Float, x: Float) {
        if (zoom == scale && left == x) return
        left = x
        zoom = scale
        redraw()
    }

    fun finish(list: LazyListState, commit: ((Float, Float) -> Unit)?) {
        if (zoom == 0f) return
        if (commit == null) {
            // A pen took over a palm pinch. Restore the original page before its next sample.
            anchor?.let { list.requestScrollToItem(it.index, -it.top) }
        } else {
            beforePinch.clear()
            // A new DOWN may already be in the Initial pass. Update native
            // hit testing before that event, without waiting for recomposition.
            if (!scaling) for (view in views.keys) {
                when (view) {
                    is InkCanvasView -> view.applyDocumentViewport(zoom, left)
                    is PdfPageReaderView -> view.settlePan(left)
                }
            }
            commit(zoom, left)
        }
        anchor = null
        lastLayout = null
        lastIndex = -1
        residualY = 0f
        wasExpanding = false
        projectedLeft = 0f
        zoom = 0f
        redraw()
    }
}

/**
 * When the nib interrupts a two-palm pinch, requestScrollToItem takes effect on
 * the next layout. A complete stroke, including its DOWN, may arrive before
 * then. Convert the stylus to its pre-pinch page without discarding any samples
 * or changing the event delivered to another page. X is already page-local
 * because the preview only scales the slot vertically.
 */
internal class PinchPenHandoff {
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var top = 0

    fun remap(page: View, preview: DocumentPreview?, pen: DocumentPenState?, event: MotionEvent): MotionEvent? {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_CANCEL) pointer = MotionEvent.INVALID_POINTER_ID
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) &&
            pen?.displacedDown == true && FingerDrawing.isPen(event, event.actionIndex)) {
            top = preview?.topBeforePinch(page) ?: return null
            pen.displacedDown = false
            pointer = event.getPointerId(event.actionIndex)
        }
        if (pointer == MotionEvent.INVALID_POINTER_ID) return null
        val at = event.findPointerIndex(pointer)
        if (action == MotionEvent.ACTION_UP || at < 0 ||
            (action == MotionEvent.ACTION_POINTER_UP && event.actionIndex == at)) pointer = MotionEvent.INVALID_POINTER_ID
        if (at < 0) return null
        val dy = (if (Build.VERSION.SDK_INT >= 29) event.getRawY(at) - event.getY(at)
            else event.rawY - event.y) - top
        if (kotlin.math.abs(dy) < .5f) return null
        return MotionEvent.obtain(event).apply { offsetLocation(0f, dy) }
    }
}

internal fun Modifier.sheetSlot(preview: DocumentPreview, baseHeightPx: Float, committedZoom: Float) =
    layout { measurable, constraints ->
        val page = measurable.measure(constraints)
        val scale = preview.zoom
        val slotHeight = if (scale <= 0f || scale == committedZoom) page.height
            else (baseHeightPx * scale).roundToInt().coerceAtLeast(1)
        layout(page.width, slotHeight) {
            page.placeWithLayer(0, 0) {
                transformOrigin = TransformOrigin(0f, 0f)
                translationY = preview.residualY
            scaleY = slotHeight.toFloat() / page.height.coerceAtLeast(1)
            }
        }
    }

/** A single inside edge. The desk and the last page never get a frame. */
internal class PageSeam(private val view: View) {
    var visible = false
        set(value) { if (field != value) { field = value; view.invalidate() } }
    private val paint = Paint()
    // A texture made at a fractional zoom can end in a partly transparent texel.
    // Cover the last row with paper, including when the divider is switched off.
    fun fillEdge(canvas: Canvas, left: Float, right: Float, color: Int) {
        paint.color = color
        canvas.drawRect(left, view.height - 2f, right, view.height.toFloat(), paint)
    }
    fun draw(canvas: Canvas, left: Float, right: Float, dark: Boolean, scaleY: Float = 1f) {
        if (!visible || right <= left) return
        paint.color = if (dark) 0x38FFFFFF else 0x30000000
        val thickness = (view.resources.displayMetrics.density * .65f).coerceAtLeast(1f) / scaleY
        val bottom = view.height.toFloat()
        canvas.drawRect(left, bottom - thickness, right, bottom, paint)
    }
}

internal const val SEAMLESS_READING = "seamlessReading"

/** Shared with the reader, including when the note and PDF are open side by side. */
@Composable
internal fun rememberSeamlessReading(prefs: SharedPreferences): Boolean {
    var seamless by remember(prefs) { mutableStateOf(prefs.getBoolean(SEAMLESS_READING, false)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            if (key == SEAMLESS_READING || key == null) seamless = p.getBoolean(SEAMLESS_READING, false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return seamless
}
