package com.allient.folio

import android.content.Context
import android.graphics.Matrix
import android.os.Build
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput

/** UI-thread adapter: only accepted, pressure-remapped document points enter Ink authoring. */
@RequiresApi(29)
internal class FrontBufferedInkController(
    private val host: FrameLayout,
    private val engine: JetpackInkEngine,
    private val onVisibilityChanged: () -> Unit,
) {
    private var authoring: InProgressStrokesView? = null
    private var frame: WetInkFrame? = null
    // Before each frame, and before the surface's own listener: the page may have been scrolled under the window.
    private val placement = ViewTreeObserver.OnPreDrawListener { place(); true }
    private var active: InProgressStrokeId? = null
    private var lastPoint: InkPoint? = null
    private var activeStyle: BrushStyle? = null
    private val batch = MutableStrokeInputBatch()
    private val transform = Matrix()
    private val pending = linkedMapOf<InProgressStrokeId, InkStroke>()
    private val delayedOpaqueFinish = linkedMapOf<InProgressStrokeId, Runnable>()
    private var surfaceVoted = false
    private var attached = false
    private var eagerInitDone = false
    private var pendingResetAfterActive = false
    var hasHandedOff = false
        private set
    val hasActive: Boolean get() = active != null
    val hasPending: Boolean get() = pending.isNotEmpty()

    /**
     * Whether the authoring view has finished eager initialization, is laid out, and any backing
     * [SurfaceView] has a valid surface. Until ready, [InkCanvasView] keeps the immediate Canvas
     * live-ink fallback active so the very first stroke on a page always renders reliably.
     */
    private val isReady: Boolean
        get() {
            val view = authoring ?: return false
            val container = frame ?: return false
            if (!attached || !eagerInitDone || !view.isAttachedToWindow || !view.isLaidOut || view.width <= 0 || view.height <= 0) return false
            if (!container.isAttachedToWindow || container.width <= 0 || container.height <= 0) return false
            val surface = findSurfaceView(view)
            return surface == null || (surface.isAttachedToWindow && surface.width > 0 && surface.height > 0 && surface.holder?.surface?.isValid == true)
        }
    /** Strokes the page must not draw yet: see-through ink would look darker while the wet layer still shows it too. */
    fun isPending(modelId: String) = pending.values.any { it.id == modelId && !overlaps(it) }

    fun dryStrokes(strokes: List<InkStroke>): List<InkStroke> {
        // Opaque ink is already visible on paper. Avoid copying a whole page for each pen lift.
        if (pending.values.all(::overlaps)) return strokes
        return strokes.filterNot { isPending(it.id) }
    }

    private fun overlaps(stroke: InkStroke) = android.graphics.Color.alpha(stroke.color) == 255

    private val finished = object : InProgressStrokesFinishedListener {
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
            val view = authoring ?: return
            if (!attached) return
            hasHandedOff = true
            var reveal = false
            for ((id, stroke) in strokes) pending.remove(id)?.let { source ->
                if (!overlaps(source)) { engine.cacheCompleted(source, stroke); reveal = true }
            }
            // Reveal translucent strokes and remove their wet-layer copies in the SAME UI loop, as
            // required by Ink's handoff contract. The page already shows the opaque ones.
            if (reveal) onVisibilityChanged()
            view.removeFinishedStrokes(strokes.keys)
        }
    }

    fun attach() {
        attached = true
        host.viewTreeObserver.addOnPreDrawListener(placement)
        createAuthoring()
    }

    private fun createAuthoring() {
        hasHandedOff = false
        val view = InProgressStrokesView(host.context).apply {
            isClickable = false
            addFinishedStrokesListener(finished)
        }
        authoring = view
        // Leave Ink's low-latency helper selection automatic. Do not set restricted
        // useHighLatencyRenderHelper, handoffDebounceTimeMs, flush, or sync APIs.
        val match = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        frame = WetInkFrame(host.context).also {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            it.addView(view, match)
            host.addView(it, FrameLayout.LayoutParams(match))
        }
        eagerInitDone = false
        surfaceVoted = false
        view.post {
            if (attached && authoring === view && view.isAttachedToWindow) {
                view.eagerInit()
                eagerInitDone = true
                voteChildSurface(view)
            }
        }
    }

    private fun voteChildSurface(view: View) {
        if (surfaceVoted) return
        findSurfaceView(view)?.let { sv ->
            surfaceVoted = true
            HighRefreshRate.voteSurfaceView(sv)
        }
    }

    private fun removeAuthoring() {
        eagerInitDone = false
        authoring?.removeFinishedStrokesListener(finished)
        authoring = null
        frame?.let(host::removeView)
        frame = null
    }

    /**
     * Keeps the wet layer over the part of the page the window shows. Wet strokes are drawn at the place the layer had
     * when they started, so it stays with the page until they are handed over.
     */
    private fun place() {
        val frame = frame ?: return
        authoring?.let(::voteChildSurface)
        if (hasActive || hasPending) return
        frame.moveOverWindow(host)
    }

    // Ink units of the stroke being written: the page's own height on a wide page (JetpackInkEngine.heightUnits).
    private var heightUnits = JetpackInkEngine.DOCUMENT_HEIGHT

    private fun input(point: InkPoint, style: BrushStyle): StrokeInput = StrokeInput.create(
        x = point.x * JetpackInkEngine.DOCUMENT_WIDTH,
        y = point.y * heightUnits,
        elapsedTimeMillis = point.elapsedMillis,
        toolType = InputToolType.STYLUS,
        pressure = pressure(point, style),
    )

    private fun pressure(point: InkPoint, style: BrushStyle) =
        engine.inputPressure(point, style)

    fun append(point: InkPoint, style: BrushStyle, width: Int, height: Int, zoom: Float, panX: Float, panY: Float): Boolean {
        val id = active
        if (id == null) {
            if (!isReady) return false
            // A reset replaces the authoring view. Let the canvas draw this entire stroke
            // while the new surface warms up.
            if (hasPending && frame?.isOverWindow(host) == false) {
                reset()
                return false
            }
            place()
        }
        val view = authoring ?: return false
        if (id == null) {
            heightUnits = engine.unitsFor(width.toFloat(), height.toFloat())
            transform.setScale(width / JetpackInkEngine.DOCUMENT_WIDTH * zoom, height / heightUnits * zoom)
            transform.postTranslate(panX - (frame?.translationX ?: 0f), panY - (frame?.translationY ?: 0f))
            // Start/finish inputs are owned by Ink's render-thread queue: don't mutate them.
            active = view.startStroke(input(point, style), engine.brushFor(style), transform)
            activeStyle = style
        } else {
            batch.clear()
            batch.add(InputToolType.STYLUS, point.x * JetpackInkEngine.DOCUMENT_WIDTH,
                point.y * heightUnits, point.elapsedMillis, pressure = pressure(point, style))
            // Ink copies the batch into its input queue before returning.
            view.addToStroke(batch, id)
        }
        lastPoint = point
        return true
    }

    fun finish(source: InkStroke) {
        val id = active ?: return
        val last = checkNotNull(lastPoint)
        val style = checkNotNull(activeStyle)
        pending[id] = source
        active = null; lastPoint = null; activeStyle = null
        if (pendingResetAfterActive) {
            reset()
            return
        }
        // Last accepted sample only. No fabricated nib-lift coordinate or zero-pressure tail.
        val end = input(last, style)
        val view = authoring
        // Finishing makes Ink hide the wet layer, and some phones show that a few frames before the page with the saved
        // stroke, so the stroke blinked (issue #33). The page draws opaque ink at once and the wet copy stays a little longer.
        if (!overlaps(source)) view?.finishStroke(end, id)
        else {
            val task = Runnable {
                delayedOpaqueFinish.remove(id)
                if (view != null && authoring === view && id in pending) view.finishStroke(end, id)
            }
            delayedOpaqueFinish[id] = task
            host.postDelayed(task, HANDOFF_OVERLAP_MS)
        }
        onVisibilityChanged()
    }

    fun cancelActive() {
        active?.let { authoring?.cancelStroke(it) }
        active = null; lastPoint = null; activeStyle = null
        if (pendingResetAfterActive) reset()
    }

    fun reconcile(strokes: List<InkStroke>) {
        if (pending.values.any { source -> strokes.none { it.id == source.id && it == source } }) {
            if (hasActive) pendingResetAfterActive = true else reset()
        }
    }

    /**
     * Clears delayed opaque wet copies without tearing down the hardware SurfaceView.
     * Dry opaque strokes are already persisted and drawn by the page, so zooming/resizing right after
     * lifting the pen never triggers a SurfaceView destroy/recreate flash or eagerInit stall.
     */
    fun settleForViewportChange() {
        if (hasActive) cancelActive()
        if (delayedOpaqueFinish.isNotEmpty()) {
            val view = authoring
            val entries = delayedOpaqueFinish.entries.toList()
            delayedOpaqueFinish.clear()
            for ((id, task) in entries) {
                host.removeCallbacks(task)
                pending.remove(id)
                view?.cancelStroke(id)
            }
        }
        if (pending.isNotEmpty()) reset()
    }

    /** Viewport/tool/document edits use the already persisted vectors instead of stale wet ink. */
    fun reset() {
        pendingResetAfterActive = false
        if (delayedOpaqueFinish.isNotEmpty()) {
            delayedOpaqueFinish.values.forEach { host.removeCallbacks(it) }
            delayedOpaqueFinish.clear()
        }
        if (!hasActive && !hasPending) return
        cancelActive()
        pending.clear()
        removeAuthoring()
        if (attached) createAuthoring()
        onVisibilityChanged()
    }

    fun detach() {
        attached = false
        pendingResetAfterActive = false
        delayedOpaqueFinish.values.forEach { host.removeCallbacks(it) }
        delayedOpaqueFinish.clear()
        cancelActive(); pending.clear()
        host.viewTreeObserver.removeOnPreDrawListener(placement)
        removeAuthoring()
        onVisibilityChanged()
    }

    private companion object {
        /** Longer than the frames the page needs to reach the screen, at any refresh rate. */
        const val HANDOFF_OVERLAP_MS = 100L
    }

    private fun findSurfaceView(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findSurfaceView(view.getChildAt(it)) }
        else -> null
    }
}

/**
 * Holds Ink's wet layer, never bigger than the window. The layer is a surface with buffers of its own size, and in the
 * Scroll layout a page view is as tall as the zoomed page: past the GPU's largest texture (8192 or 16384 px) the buffer
 * has no Skia surface and libhwui crashes the app (`SkiaPipeline::renderFrame`, issue #44).
 */
private class WetInkFrame(context: Context) : FrameLayout(context) {
    private val at = IntArray(2)

    private fun windowWidth() = rootView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    private fun windowHeight() = rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(
        MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(widthMeasureSpec), windowWidth()), MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(heightMeasureSpec), windowHeight()), MeasureSpec.EXACTLY),
    )

    private fun offsetX(host: View) = (-at[0]).coerceIn(0, (host.width - width).coerceAtLeast(0)).toFloat()
    private fun offsetY(host: View) = (-at[1]).coerceIn(0, (host.height - height).coerceAtLeast(0)).toFloat()

    fun isOverWindow(host: View): Boolean {
        host.getLocationInWindow(at)
        return translationX == offsetX(host) && translationY == offsetY(host)
    }

    fun moveOverWindow(host: View) {
        // The window can change size while the page keeps its own.
        if (host.width > 0 && host.height > 0 &&
            (width != minOf(host.width, windowWidth()) || height != minOf(host.height, windowHeight()))) {
            requestLayout()
        }
        host.getLocationInWindow(at)
        val nx = offsetX(host); val ny = offsetY(host)
        if (translationX != nx) translationX = nx
        if (translationY != ny) translationY = ny
    }
}
