package com.allient.folio

import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import android.view.ViewConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** A page view whose finger gesture the list around it can end. */
internal interface PenPage { fun cancelFingerGesture() }

/**
 * What the page views of one continuous document (a PDF, or a notebook's Scroll layout) know about the pen. Every page
 * is its own view, so a palm resting on the next page must be rejected there too.
 */
internal class DocumentPenState {
    val proximity = PenProximity()
    /** The page the pen is touching, if any. */
    var contact: PenPage? = null
    /** Pages with a finger gesture in progress, ended when the pen lands on any page. */
    val fingers = mutableSetOf<PenPage>()
    /** A page is using the finger to drag something (a selection, a sticker, the ruler), so it must not scroll. */
    var grabbed = false
    /** The current finger gesture scrolled the book, so it is not a tap. */
    var scrolled = false
    /** The current finger gesture became a pinch, or is dragging the fast-scroll handle. */
    var pinched = false
    /** Also covers a new page receiving its own ACTION_DOWN from a split pointer stream. */
    var navigating = false
    /** The pen's touch-down was mapped through a pinch preview: the page starts the stroke at its next position. */
    var displacedDown = false
    /**
     * The fingers belong to a scroll or a pinch: the pages drop what they were writing with them. Nothing is consumed in
     * Compose for this, which would also keep a pen landing afterwards from ever reaching its page.
     */
    fun takeFingers() {
        if (fingers.isEmpty()) return
        fingers.toList().forEach { it.cancelFingerGesture() }
    }
    fun blocks(time: Long) = contact != null || proximity.near(time)
    /** Blocks navigation (scroll/pinch) only while the pen is touching or actively hovering, never right after clean pen-up. */
    fun blocksNavigation(time: Long) = contact != null || proximity.hovering(time)
}

/**
 * A single owner for list drag, pan, pinch and fling. Keep the native input stream alive in
 * writing tools: consuming a finger would also consume a pen that lands beside it later.
 * In reading mode the native view keeps taps, handles and long-press selection until drag slop.
 */
internal fun Modifier.documentGestures(
    list: LazyListState, preview: DocumentPreview, pen: DocumentPenState,
    oneFinger: Boolean, slide: Boolean, pinch: Boolean, writing: Boolean,
    zoomRange: ClosedFloatingPointRange<Float>,
    zoom: () -> Float, left: () -> Float, bound: (Float, Float) -> Float,
    commit: (Float, Float) -> Unit,
    held: () -> Boolean = { false }, scroll: (Float) -> Unit = { list.dispatchRawDelta(it) },
    finishPull: (commit: Boolean) -> Boolean = { false },
    stylusScroll: Boolean = false,
): Modifier = composed {
    val readZoom by rememberUpdatedState(zoom)
    val readLeft by rememberUpdatedState(left)
    val clamp by rememberUpdatedState(bound)
    val heldByControl by rememberUpdatedState(held)
    val save by rememberUpdatedState(commit)
    val range by rememberUpdatedState(zoomRange)
    val pull by rememberUpdatedState(scroll)
    val endPull by rememberUpdatedState(finishPull)
    val config = ViewConfiguration.get(LocalContext.current)
    pointerInput(list, preview, pen, oneFinger, slide, pinch, writing, stylusScroll) {
        val motion = PaperMotion(config.scaledMaximumFlingVelocity.toDouble())
        val velocity = NavigationVelocity(viewConfiguration.touchSlop)
        coroutineScope {
            var fling: Job? = null
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // Cancel and commit synchronously before the native page sees
                // this DOWN. A cancelled job must never settle a later gesture.
                motion.down(down.uptimeMillis, down.type == PointerType.Touch)
                fling?.let {
                    fling = null
                    it.cancel()
                    preview.setGliding(false)
                    preview.finish(list, save)
                }
                endPull(false)
                pen.scrolled = false
                pen.grabbed = false
                pen.displacedDown = false
                pen.pinched = false
                pen.navigating = false
                val penDrag = stylusScroll && (down.type == PointerType.Stylus || down.type == PointerType.Eraser)
                if (down.isConsumed || heldByControl() || (!penDrag && down.type != PointerType.Touch) ||
                    (writing && pen.blocksNavigation(down.uptimeMillis))) return@awaitEachGesture
                val origin = readLeft()
                val startedOnPaper = down.position.x in origin..(origin + size.width * readZoom())
                val intent = ScrollIntent(viewConfiguration.touchSlop)
                val span = PinchSpan()
                velocity.reset()
                var centre = down.position
                var count = 1
                var finished = false
                var moving = false
                velocity.add(down.uptimeMillis, centre.x, centre.y)
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val time = event.changes.first().uptimeMillis
                        val hasPen = event.changes.any { it.type == PointerType.Stylus || it.type == PointerType.Eraser }
                        if (heldByControl() || pen.pinched || event.changes.any { it.isConsumed } ||
                            (!penDrag && hasPen) || (writing && pen.blocksNavigation(time))) {
                            if (hasPen && preview.scaling) pen.displacedDown = true
                            break
                        }
                        val pressed = if (event.changes.all { it.pressed }) event.changes else event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (!writing && (moving || intent.multi)) event.changes.forEach { it.consume() }
                            val pulled = endPull(startedOnPaper && moving && intent.canPull())
                            val launch = if (penDrag) null else velocity.estimate(time)
                            val willFling = moving && slide && !pulled && motion.start(launch, time, System.nanoTime())
                            if (willFling) preview.setGliding(true)
                            preview.finish(list, save)
                            finished = true
                            if (willFling) {
                                val scale = readZoom()
                                val startX = readLeft()
                                val width = size.width
                                fling = this@coroutineScope.launch {
                                    val owner = coroutineContext[Job]
                                    var x = startX
                                    var replaced = false
                                    try {
                                        list.scroll {
                                            while (motion.running) {
                                                val frame = withFrameNanos { it }
                                                replaced = readZoom() != scale || readLeft() != startX || size.width != width
                                                if (replaced || heldByControl() ||
                                                    (writing && pen.blocksNavigation(android.os.SystemClock.uptimeMillis()))) break
                                                if (!motion.step(frame)) continue
                                                val target = x + motion.dx
                                                val next = clamp(target, scale)
                                                if (next != x) preview.glide(scale, next)
                                                x = next
                                                // Bypass pull-to-add and preserve LazyList's subpixel accumulator.
                                                val delta = -motion.dy
                                                val hitEnd = delta != 0f && kotlin.math.abs(scrollBy(delta) - delta) > .5f
                                                motion.clipped(next != target, hitEnd)
                                            }
                                        }
                                    } finally {
                                        if (fling === owner) {
                                            fling = null
                                            motion.stop()
                                            preview.setGliding(false)
                                            preview.finish(list, if (replaced) null else save)
                                        }
                                    }
                                }
                            }
                            break
                        }
                        val now = pressed.fold(Offset.Zero) { sum, change -> sum + change.position } / pressed.size.toFloat()
                        val distance = if (pressed.size == 2) (pressed[0].position - pressed[1].position).getDistance() else 0f
                        if (pressed.size != count) {
                            // No delta between different pointer sets. In particular, lifting pointer 0 does
                            // not move the document by half the span or let the remaining finger add a page.
                            when (pressed.size) {
                                1 -> velocity.survivor(time, now.x, now.y)
                                2 -> velocity.join(time, now.x, now.y)
                                else -> velocity.cancel()
                            }
                            count = pressed.size
                            centre = now
                            if (count >= 2) {
                                intent.joined()
                                pen.navigating = true
                                endPull(false)
                                span.reset(distance, preview.zoom.takeIf { it > 0f } ?: readZoom(), now.x, now.y)
                                if (writing) pen.takeFingers() else event.changes.forEach { it.consume() }
                            } else if (!writing) event.changes.forEach { it.consume() }
                            continue
                        }
                        if (count > 2 || (count == 1 && !intent.multi && (!oneFinger || pen.grabbed))) continue
                        val delta = now - centre
                        val previous = centre
                        centre = now
                        val target = if (count == 2 && pinch) span.zoom(distance, viewConfiguration.touchSlop,
                            range.start, range.endInclusive, now.x, now.y) else null
                        if (count == 1) {
                            for (hist in pressed[0].historical) {
                                velocity.add(hist.uptimeMillis, hist.position.x, hist.position.y)
                            }
                        }
                        if (count == 2) {
                            val a = pressed[0].historical
                            val b = pressed[1].historical
                            var j = 0
                            for (p in a) {
                                while (j < b.size && b[j].uptimeMillis < p.uptimeMillis) j++
                                if (j < b.size && b[j].uptimeMillis == p.uptimeMillis) {
                                    val mid = (p.position + b[j].position) * .5f
                                    velocity.add(p.uptimeMillis, mid.x, mid.y)
                                }
                            }
                        }
                        velocity.add(time, now.x, now.y)
                        val drag = intent.drag(delta.x, delta.y)
                        if (!moving && target == null && !(drag && slide)) continue
                        moving = true
                        pen.scrolled = true
                        pen.navigating = true
                        if (writing) pen.takeFingers() else event.changes.forEach { it.consume() }
                        val committed = readZoom()
                        val live = preview.zoom.takeIf { it > 0f } ?: committed
                        // Keep stationary samples in the velocity history, but do not remeasure
                        // every visible page when a held pinch has not moved.
                        if (delta == Offset.Zero && (target == null || target == live)) continue
                        if (preview.scaling || target != null || (slide && delta.x != 0f)) {
                            preview.move(list, committed, readLeft(), target ?: live, previous,
                                if (slide) now else previous, clamp)
                        }
                        if (slide && !preview.scaling && delta.y != 0f) {
                            if (startedOnPaper && (intent.canPull() || (!intent.multi && delta.y > 0f))) pull(-delta.y)
                            else list.dispatchRawDelta(-delta.y)
                        }
                    }
                } finally {
                    pen.navigating = false
                    if (!finished) {
                        preview.finish(list, null)
                        endPull(false)
                    }
                }
            }
        }
    }
}
