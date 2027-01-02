package com.allient.folio

import android.content.SharedPreferences
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs
import kotlin.math.hypot

/** Tool type abstraction so [MultiFingerTapDetector] stays pure Kotlin and 100% JVM-testable. */
internal enum class TapToolType {
    Finger,
    Stylus,
    Eraser,
    Mouse,
    Palm,
    Unknown,
}

/** Normalized pointer event action for [MultiFingerTapDetector]. */
internal enum class TapEventAction {
    Down,
    PointerDown,
    Move,
    PointerUp,
    Up,
    Cancel,
}

/** Single active pointer sample in screen/view pixel coordinates. */
internal data class TapPointerSample(
    val id: Int,
    val x: Float,
    val y: Float,
    val toolType: TapToolType = TapToolType.Finger,
    /** Contact major axis diameter in pixels (0f when hardware does not report it). */
    val touchMajorPx: Float = 0f,
    /** Normalized contact area from Android MotionEvent.getSize() in [0..1] (0f when unavailable). */
    val normalizedSize: Float = 0f,
)

/** Snapshot of all pointers present in a touch event frame. */
internal data class TapPointerFrame(
    val action: TapEventAction,
    val eventTimeMs: Long,
    val pointers: List<TapPointerSample>,
    /** Pointer id that went down/up for [TapEventAction.PointerDown] / [TapEventAction.PointerUp]. */
    val actionPointerId: Int = pointers.firstOrNull()?.id ?: -1,
    val canceled: Boolean = false,
)

/** Recognized multi-finger tap outcome emitted strictly after all fingers lift. */
internal enum class MultiFingerTapResult(val defaultFeedbackLabel: String) {
    TwoFingerUndo("已撤销"),
    ThreeFingerRedo("已重做"),
}

/** Lightweight visual/haptic toast feedback payload emitted on trigger. */
internal data class MultiFingerTapFeedback(
    val result: MultiFingerTapResult,
    val label: String = result.defaultFeedbackLabel,
    val timestampMs: Long,
)

/**
 * Tunable thresholds for [MultiFingerTapDetector]. Defaults are engineered to never steal
 * two-finger pinch-zoom, single-finger scroll/drag, or resting palm contacts.
 */
internal data class MultiFingerTapConfig(
    /** Max total duration from first finger down to final finger up. */
    val maxTotalDurationMs: Long = DEFAULT_MAX_TOTAL_DURATION_MS,
    /** Max stagger between first finger down and last finger down so slow sequential touches never count. */
    val maxFingerDownSpreadMs: Long = DEFAULT_MAX_DOWN_SPREAD_MS,
    /** Max cumulative travel allowed per finger (dp). */
    val maxFingerTravelDp: Float = DEFAULT_MAX_FINGER_TRAVEL_DP,
    /** Strict upper bound on pairwise span delta (dp); change >= this aborts as pinch/spread. */
    val maxSpanChangeDp: Float = DEFAULT_MAX_SPAN_CHANGE_DP,
    /** Contact major axis above this (dp) is rejected as a palm/heel touch. */
    val maxFingerTouchMajorDp: Float = DEFAULT_MAX_TOUCH_MAJOR_DP,
    /** Normalized MotionEvent.getSize() above this is rejected as a palm/heel touch. */
    val maxFingerNormalizedSize: Float = DEFAULT_MAX_NORMALIZED_SIZE,
    /** Cooldown after a successful trigger to absorb accidental double-fires. */
    val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    companion object {
        const val DEFAULT_MAX_TOTAL_DURATION_MS = 280L
        const val DEFAULT_MAX_DOWN_SPREAD_MS = 160L
        const val DEFAULT_MAX_FINGER_TRAVEL_DP = 16f
        const val DEFAULT_MAX_SPAN_CHANGE_DP = 14f
        const val DEFAULT_MAX_TOUCH_MAJOR_DP = 36f
        const val DEFAULT_MAX_NORMALIZED_SIZE = 0.35f
        const val DEFAULT_DEBOUNCE_MS = 200L
    }
}

/**
 * High-precision passive recognizer for two-finger tap (Undo) and three-finger tap (Redo).
 *
 * Design guarantees:
 * - Only [TapToolType.Finger] pointers count; any stylus/eraser/palm/mouse pointer immediately invalidates the cycle.
 * - Tracks peak concurrent finger count across the whole gesture (`maxFingers == 2` or `3`); 1 or >=4 never triggers.
 * - Enforces total duration (`<= 280ms`), per-finger cumulative travel (`<= 16dp`), and pairwise span delta (`< 14dp`).
 * - Never consumes input events; triggers strictly when all fingers lift, with debounce and optional feedback callback.
 */
internal class MultiFingerTapDetector(
    private val config: MultiFingerTapConfig = MultiFingerTapConfig(),
    private val onTwoFingerUndo: () -> Unit = {},
    private val onThreeFingerRedo: () -> Unit = {},
    private val onFeedback: (MultiFingerTapFeedback) -> Unit = {},
    private val isBlocked: () -> Boolean = { false },
) {
    var enabled: Boolean = true

    private data class TrackedFinger(
        val id: Int,
        val downX: Float,
        val downY: Float,
        var lastX: Float,
        var lastY: Float,
        var cumulativeTravelPx: Float = 0f,
    )

    private var active = false
    private var invalidated = false
    private var firstDownTimeMs = 0L
    private var lastDownTimeMs = 0L
    private var maxFingers = 0
    private var lastTriggerTimeMs = Long.MIN_VALUE
    private val activeFingers = linkedMapOf<Int, TrackedFinger>()
    private val seenFingerIds = hashSetOf<Int>()
    private val initialPairSpans = hashMapOf<Long, Float>()

    /** Clears all in-flight gesture state (e.g. on focus loss or view detach). */
    fun reset() {
        active = false
        invalidated = false
        firstDownTimeMs = 0L
        lastDownTimeMs = 0L
        maxFingers = 0
        activeFingers.clear()
        seenFingerIds.clear()
        initialPairSpans.clear()
    }

    /**
     * Observes one touch frame passively. Returns the recognized [MultiFingerTapResult] on the exact
     * final-finger-up frame when triggered, or `null` otherwise.
     */
    fun onFrame(frame: TapPointerFrame, density: Float): MultiFingerTapResult? {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val maxTravelPx = config.maxFingerTravelDp * safeDensity
        val maxSpanChangePx = config.maxSpanChangeDp * safeDensity
        val maxTouchMajorPx = config.maxFingerTouchMajorDp * safeDensity

        if (!enabled || isBlocked()) {
            if (active) reset()
            return null
        }

        if (frame.canceled || frame.action == TapEventAction.Cancel) {
            reset()
            return null
        }

        if (frame.action == TapEventAction.Down) {
            reset()
            active = true
            firstDownTimeMs = frame.eventTimeMs
            lastDownTimeMs = frame.eventTimeMs
        }

        if (!active) return null

        // Guard against invalid timestamps or long-press duration exceeding window.
        val elapsedMs = frame.eventTimeMs - firstDownTimeMs
        if (elapsedMs < 0L || elapsedMs > config.maxTotalDurationMs) {
            invalidated = true
        }

        // Any non-finger pointer (stylus, eraser, palm, mouse) or oversized palm contact immediately aborts the gesture.
        for (p in frame.pointers) {
            if (isNonFingerOrPalm(p, maxTouchMajorPx)) {
                invalidated = true
                break
            }
        }

        if (!invalidated) {
            when (frame.action) {
                TapEventAction.Down, TapEventAction.PointerDown -> {
                    for (p in frame.pointers) {
                        val existing = activeFingers[p.id]
                        if (existing == null) {
                            if (p.id in seenFingerIds) {
                                // Lifting and re-tapping a finger inside one cycle is not a clean multi-finger tap.
                                invalidated = true
                                break
                            }
                            if (frame.eventTimeMs - firstDownTimeMs > config.maxFingerDownSpreadMs) {
                                invalidated = true
                                break
                            }
                            lastDownTimeMs = maxOf(lastDownTimeMs, frame.eventTimeMs)
                            activeFingers[p.id] = TrackedFinger(p.id, p.x, p.y, p.x, p.y)
                            seenFingerIds += p.id
                        } else {
                            if (!updateFingerTravel(existing, p.x, p.y, maxTravelPx)) {
                                invalidated = true
                                break
                            }
                        }
                    }
                    if (!invalidated) {
                        maxFingers = maxOf(maxFingers, activeFingers.size)
                        if (maxFingers > 3 || seenFingerIds.size > 3) {
                            invalidated = true
                        } else {
                            recordAndValidatePairSpans(maxSpanChangePx)
                        }
                    }
                }

                TapEventAction.Move -> {
                    for (p in frame.pointers) {
                        val existing = activeFingers[p.id]
                        if (existing != null) {
                            if (!updateFingerTravel(existing, p.x, p.y, maxTravelPx)) {
                                invalidated = true
                                break
                            }
                        }
                    }
                    if (!invalidated) {
                        recordAndValidatePairSpans(maxSpanChangePx)
                    }
                }

                TapEventAction.PointerUp -> {
                    for (p in frame.pointers) {
                        val existing = activeFingers[p.id]
                        if (existing != null && !updateFingerTravel(existing, p.x, p.y, maxTravelPx)) {
                            invalidated = true
                            break
                        }
                    }
                    if (!invalidated) {
                        recordAndValidatePairSpans(maxSpanChangePx)
                    }
                    activeFingers.remove(frame.actionPointerId)
                }

                TapEventAction.Up -> {
                    for (p in frame.pointers) {
                        val existing = activeFingers[p.id]
                        if (existing != null && !updateFingerTravel(existing, p.x, p.y, maxTravelPx)) {
                            invalidated = true
                            break
                        }
                    }
                    if (!invalidated) {
                        recordAndValidatePairSpans(maxSpanChangePx)
                    }
                    activeFingers.remove(frame.actionPointerId)
                    activeFingers.clear()
                }

                TapEventAction.Cancel -> {
                    reset()
                    return null
                }
            }
        } else {
            if (frame.action == TapEventAction.PointerUp) {
                activeFingers.remove(frame.actionPointerId)
            } else if (frame.action == TapEventAction.Up) {
                activeFingers.clear()
            }
        }

        // Only evaluate and fire once the entire touch stream finishes (all fingers lifted).
        if (frame.action == TapEventAction.Up || activeFingers.isEmpty()) {
            val result = evaluateOnRelease(frame.eventTimeMs)
            reset()
            if (result != null) {
                lastTriggerTimeMs = frame.eventTimeMs
                when (result) {
                    MultiFingerTapResult.TwoFingerUndo -> onTwoFingerUndo()
                    MultiFingerTapResult.ThreeFingerRedo -> onThreeFingerRedo()
                }
                onFeedback(MultiFingerTapFeedback(result, result.defaultFeedbackLabel, frame.eventTimeMs))
            }
            return result
        }

        return null
    }

    /** Android [MotionEvent] adapter that passively feeds [onFrame] without mutating or consuming the event. */
    fun onMotionEvent(event: MotionEvent, density: Float): MultiFingerTapResult? {
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> TapEventAction.Down
            MotionEvent.ACTION_POINTER_DOWN -> TapEventAction.PointerDown
            MotionEvent.ACTION_MOVE -> TapEventAction.Move
            MotionEvent.ACTION_POINTER_UP -> TapEventAction.PointerUp
            MotionEvent.ACTION_UP -> TapEventAction.Up
            MotionEvent.ACTION_CANCEL -> TapEventAction.Cancel
            else -> return null
        }
        val count = event.pointerCount
        val samples = ArrayList<TapPointerSample>(count)
        for (i in 0 until count) {
            samples.add(
                TapPointerSample(
                    id = event.getPointerId(i),
                    x = event.getX(i),
                    y = event.getY(i),
                    toolType = mapMotionToolType(event.getToolType(i)),
                    touchMajorPx = event.getTouchMajor(i),
                    normalizedSize = event.getSize(i),
                ),
            )
        }
        val actionPointerId = if (event.actionIndex in 0 until count) event.getPointerId(event.actionIndex) else -1
        val canceled = action == TapEventAction.Cancel || (event.flags and MotionEvent.FLAG_CANCELED) != 0
        return onFrame(
            TapPointerFrame(
                action = action,
                eventTimeMs = event.eventTime,
                pointers = samples,
                actionPointerId = actionPointerId,
                canceled = canceled,
            ),
            density = density,
        )
    }

    private fun evaluateOnRelease(upTimeMs: Long): MultiFingerTapResult? {
        if (invalidated) return null
        val totalDuration = upTimeMs - firstDownTimeMs
        if (totalDuration < 0L || totalDuration > config.maxTotalDurationMs) return null
        if (lastDownTimeMs - firstDownTimeMs > config.maxFingerDownSpreadMs) return null
        if (maxFingers != seenFingerIds.size) return null
        if (lastTriggerTimeMs != Long.MIN_VALUE && upTimeMs - lastTriggerTimeMs < config.debounceMs) return null
        return when (maxFingers) {
            2 -> MultiFingerTapResult.TwoFingerUndo
            3 -> MultiFingerTapResult.ThreeFingerRedo
            else -> null
        }
    }

    private fun isNonFingerOrPalm(sample: TapPointerSample, maxTouchMajorPx: Float): Boolean {
        if (sample.toolType != TapToolType.Finger) return true
        if (sample.touchMajorPx.isFinite() && sample.touchMajorPx > maxTouchMajorPx) return true
        if (sample.normalizedSize.isFinite() && sample.normalizedSize > config.maxFingerNormalizedSize) return true
        return false
    }

    private fun updateFingerTravel(finger: TrackedFinger, x: Float, y: Float, maxTravelPx: Float): Boolean {
        if (!x.isFinite() || !y.isFinite()) return false
        val step = hypot(x - finger.lastX, y - finger.lastY)
        finger.cumulativeTravelPx += step
        finger.lastX = x
        finger.lastY = y
        val fromDown = hypot(x - finger.downX, y - finger.downY)
        return finger.cumulativeTravelPx <= maxTravelPx && fromDown <= maxTravelPx
    }

    private fun recordAndValidatePairSpans(maxSpanChangePx: Float) {
        if (activeFingers.size < 2) return
        val list = activeFingers.values.toList()
        for (i in 0 until list.size) {
            for (j in i + 1 until list.size) {
                val a = list[i]
                val b = list[j]
                val key = pairKey(a.id, b.id)
                val dist = hypot(a.lastX - b.lastX, a.lastY - b.lastY)
                val initial = initialPairSpans[key]
                if (initial == null) {
                    initialPairSpans[key] = dist
                } else if (abs(dist - initial) >= maxSpanChangePx) {
                    invalidated = true
                    return
                }
            }
        }
    }

    private fun pairKey(a: Int, b: Int): Long {
        val lo = minOf(a, b).toLong() and 0xFFFFFFFFL
        val hi = maxOf(a, b).toLong() and 0xFFFFFFFFL
        return (lo shl 32) or hi
    }

    companion object {
        fun mapMotionToolType(toolType: Int): TapToolType = when (toolType) {
            MotionEvent.TOOL_TYPE_FINGER -> TapToolType.Finger
            MotionEvent.TOOL_TYPE_STYLUS -> TapToolType.Stylus
            MotionEvent.TOOL_TYPE_ERASER -> TapToolType.Eraser
            MotionEvent.TOOL_TYPE_MOUSE -> TapToolType.Mouse
            5 -> TapToolType.Palm // MotionEvent.TOOL_TYPE_PALM on API 34+
            else -> TapToolType.Unknown
        }

        fun mapComposePointerType(type: PointerType): TapToolType = when (type) {
            PointerType.Touch -> TapToolType.Finger
            PointerType.Stylus -> TapToolType.Stylus
            PointerType.Eraser -> TapToolType.Eraser
            PointerType.Mouse -> TapToolType.Mouse
            else -> TapToolType.Unknown
        }
    }
}

// The old combined toggle was on by default. Neither new shortcut inherits it.
internal data class TapBindings(
    val two: PenClickAction = PenClickAction.None,
    val three: PenClickAction = PenClickAction.None,
) {
    val enabled get() = two != PenClickAction.None || three != PenClickAction.None

    fun write(prefs: SharedPreferences) {
        prefs.edit().putString(TWO, two.key).putString(THREE, three.key).apply()
    }

    companion object {
        private const val TWO = "twoFingerTapAction"
        private const val THREE = "threeFingerTapAction"
        val choices = listOf(PenClickAction.None, PenClickAction.Undo, PenClickAction.Redo,
            PenClickAction.SwitchEraser, PenClickAction.Lasso)
        fun read(prefs: SharedPreferences): TapBindings {
            fun readAction(key: String) = choices.firstOrNull { it.key == prefs.getString(key, null) } ?: PenClickAction.None
            return TapBindings(readAction(TWO), readAction(THREE))
        }
    }
}

@Composable
internal fun TapBindingSettings(value: TapBindings, update: (TapBindings) -> Unit) {
    val label: @Composable (PenClickAction) -> String = { if (it == PenClickAction.None) "关闭" else penClickActionLabel(it) }
    PenChoice("双指轻点", "two-finger-tap", value.two, TapBindings.choices, label) { update(value.copy(two = it)) }
    PenChoice("三指轻点", "three-finger-tap", value.three, TapBindings.choices, label) { update(value.copy(three = it)) }
}

internal class TapShortcuts(val bindings: TapBindings, val perform: (String, PenClickAction) -> Unit)

/** Observe passively, dispatch once on last lift and install no handler when both actions are off. */
internal fun Modifier.tapShortcuts(
    shortcuts: TapShortcuts?,
    paneId: String,
    isBlocked: () -> Boolean = { false },
): Modifier {
    if (shortcuts == null || !shortcuts.bindings.enabled) return this
    return observeTaps(shortcuts, paneId, isBlocked)
}

private fun Modifier.observeTaps(shortcuts: TapShortcuts, paneId: String, isBlocked: () -> Boolean): Modifier = composed {
    val density = LocalDensity.current.density
    val latestPerform by rememberUpdatedState(shortcuts.perform)
    val latestBlocked by rememberUpdatedState(isBlocked)
    val bindings = shortcuts.bindings
    val detector = remember(bindings, paneId) {
        fun run(action: PenClickAction) {
            if (action != PenClickAction.None) latestPerform(paneId, action)
        }
        MultiFingerTapDetector(
            onTwoFingerUndo = { run(bindings.two) },
            onThreeFingerRedo = { run(bindings.three) },
            isBlocked = { latestBlocked() },
        )
    }
    pointerInput(detector, density) {
        awaitPointerEventScope {
            val previousPressedIds = linkedSetOf<Int>()
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val changes = event.changes
                if (changes.isEmpty()) continue
                val timeMs = changes.maxOf { it.uptimeMillis }
                val currentlyPressed = changes.filter { it.pressed }
                val newlyDown = changes.filter { it.pressed && it.id.value.toInt() !in previousPressedIds }
                val newlyUp = changes.filter { !it.pressed && it.id.value.toInt() in previousPressedIds }

                val samples = changes.map { c ->
                    TapPointerSample(
                        id = c.id.value.toInt(),
                        x = c.position.x,
                        y = c.position.y,
                        toolType = MultiFingerTapDetector.mapComposePointerType(c.type),
                    )
                }

                when {
                    previousPressedIds.isEmpty() && newlyDown.isNotEmpty() -> {
                        val first = newlyDown.first()
                        detector.onFrame(
                            TapPointerFrame(
                                action = TapEventAction.Down,
                                eventTimeMs = timeMs,
                                pointers = samples.filter { it.id == first.id.value.toInt() },
                                actionPointerId = first.id.value.toInt(),
                            ),
                            density = density,
                        )
                        for (i in 1 until newlyDown.size) {
                            val extra = newlyDown[i]
                            val activeNow = newlyDown.take(i + 1).map { it.id.value.toInt() }.toSet()
                            detector.onFrame(
                                TapPointerFrame(
                                    action = TapEventAction.PointerDown,
                                    eventTimeMs = timeMs,
                                    pointers = samples.filter { it.id in activeNow },
                                    actionPointerId = extra.id.value.toInt(),
                                ),
                                density = density,
                            )
                        }
                    }

                    newlyDown.isNotEmpty() -> {
                        for (downChange in newlyDown) {
                            detector.onFrame(
                                TapPointerFrame(
                                    action = TapEventAction.PointerDown,
                                    eventTimeMs = timeMs,
                                    pointers = samples.filter { ch -> currentlyPressed.any { it.id.value.toInt() == ch.id } },
                                    actionPointerId = downChange.id.value.toInt(),
                                ),
                                density = density,
                            )
                        }
                    }

                    newlyUp.isNotEmpty() -> {
                        val allLifted = currentlyPressed.isEmpty()
                        for (i in newlyUp.indices) {
                            val upChange = newlyUp[i]
                            val isFinal = allLifted && i == newlyUp.lastIndex
                            detector.onFrame(
                                TapPointerFrame(
                                    action = if (isFinal) TapEventAction.Up else TapEventAction.PointerUp,
                                    eventTimeMs = timeMs,
                                    pointers = samples,
                                    actionPointerId = upChange.id.value.toInt(),
                                ),
                                density = density,
                            )
                        }
                    }

                    currentlyPressed.isNotEmpty() -> {
                        detector.onFrame(
                            TapPointerFrame(
                                action = TapEventAction.Move,
                                eventTimeMs = timeMs,
                                pointers = samples.filter { ch -> currentlyPressed.any { it.id.value.toInt() == ch.id } },
                            ),
                            density = density,
                        )
                    }
                }

                previousPressedIds.clear()
                for (c in currentlyPressed) previousPressedIds += c.id.value.toInt()
            }
        }
    }
}
