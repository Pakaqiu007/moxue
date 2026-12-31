package com.allient.folio

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * Pen pressure settings shared by the whole app. They live in the same preferences file the
 * notebook editor already used, so the editor's Pressure panel and the global settings edit
 * one configuration.
 */
internal object PenSettings {
    private const val FILE = "editor"
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** Contact below this pressure is treated as hovering. Read on every pen touch. */
    @Volatile var threshold: Float = pressureProfiles[1].threshold
        private set(value) { field = value; thresholdState.floatValue = value }

    /** The same value for Compose, provided to every screen as LocalPenThreshold. */
    val thresholdState = mutableFloatStateOf(pressureProfiles[1].threshold)

    fun init(context: Context) {
        if (listener != null) return
        val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        threshold = preferences.getFloat("threshold", pressureProfiles[1].threshold)
        PenButtonPolicy.sync(PenButtonSettings.read(preferences))
        // SharedPreferences keeps listeners weakly, so hold the reference here.
        listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "threshold") threshold = prefs.getFloat("threshold", pressureProfiles[1].threshold)
            if (key == null || key in PenButtonSettings.KEYS) PenButtonPolicy.sync(PenButtonSettings.read(prefs))
        }.also(preferences::registerOnSharedPreferenceChangeListener)
        installDialogFilter()
    }

    /**
     * Dialogs have their own window, which the activity's touch filter never sees. Every Compose
     * root reports itself here; the ones inside a dialog get the same filter on their window.
     */
    private fun installDialogFilter() {
        val previous = androidx.compose.ui.platform.ViewRootForTest.onViewCreatedCallback
        androidx.compose.ui.platform.ViewRootForTest.onViewCreatedCallback = { root ->
            previous?.invoke(root)
            if (root.view.isAttachedToWindow) filterDialogOf(root.view)
            root.view.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: android.view.View) = filterDialogOf(view)
                override fun onViewDetachedFromWindow(view: android.view.View) = Unit
            })
        }
    }
}

private fun filterDialogOf(view: android.view.View) {
    var parent = view.parent
    while (parent != null && parent !is androidx.compose.ui.window.DialogWindowProvider) parent = parent.parent
    val window = (parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return
    val callback = window.callback ?: return
    if (callback !is PenFilteringCallback) window.callback = PenFilteringCallback(callback)
}

private class PenFilteringCallback(private val delegate: android.view.Window.Callback) : android.view.Window.Callback by delegate {
    private val filter = PenPressureFilter()
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = filter.dispatch(event) { delegate.dispatchTouchEvent(it) }
}

/**
 * Whether a stylus touch sample represents real screen contact under [threshold].
 * Android only dispatches ACTION_DOWN/ACTION_MOVE on physical screen contact (hover uses
 * ACTION_HOVER_*). Waking Bluetooth styluses and pressureless pens often report pressure == 0f
 * on initial contact frames; accepting 0f on ACTION_DOWN (and consecutive 0f frames before any
 * positive pressure arrives) prevents dropping the first stroke while still letting a later drop
 * to low/zero pressure separate strokes once real pressure telemetry is active.
 */
internal fun isFirmStylusContact(
    pressure: Float,
    threshold: Float,
    isDown: Boolean,
    zeroPressureGesture: Boolean,
): Boolean {
    if (!pressure.isFinite() || pressure < 0f) return false
    if (threshold <= 0f) return true
    if (pressure > threshold) return true
    return pressure == 0f && (isDown || zeroPressureGesture)
}

internal enum class PenFilterDecision { Pass, SynthesizeDown, Drop }

/** Pure state machine for [PenPressureFilter], extracted for JVM unit testing. */
internal class PenPressureFilterState {
    var engaged = false
        private set
    var zeroPressureGesture = false
        private set

    fun reset() {
        engaged = false
        zeroPressureGesture = false
    }

    fun onDown(pressure: Float, threshold: Float): PenFilterDecision {
        zeroPressureGesture = pressure == 0f
        engaged = isFirmStylusContact(pressure, threshold, isDown = true, zeroPressureGesture = false)
        return if (engaged) PenFilterDecision.Pass else PenFilterDecision.Drop
    }

    fun onMove(pressure: Float, threshold: Float): PenFilterDecision {
        if (pressure > 0f) zeroPressureGesture = false
        if (engaged) return PenFilterDecision.Pass
        return if (isFirmStylusContact(pressure, threshold, isDown = false, zeroPressureGesture = zeroPressureGesture)) {
            engaged = true
            PenFilterDecision.SynthesizeDown
        } else PenFilterDecision.Drop
    }

    fun onUpOrCancel(): PenFilterDecision {
        val was = engaged
        reset()
        return if (was) PenFilterDecision.Pass else PenFilterDecision.Drop
    }
}

/**
 * Drops pen contact that is lighter than the global threshold, for any screen: library, reader and
 * notebooks. A touch that starts too lightly is held back and becomes a normal press (ACTION_DOWN)
 * the moment the pen presses firmly enough, so hovering never taps or drags anything.
 */
internal class PenPressureFilter(
    private val thresholdProvider: () -> Float = { PenSettings.threshold },
) {
    private val state = PenPressureFilterState()
    private var joinedId = MotionEvent.INVALID_POINTER_ID
    private var joinedAt = 0L
    private var ignorePalms = false
    private var trailingPen = MotionEvent.INVALID_POINTER_ID
    private val palm = MotionEvent.PointerProperties()
    private val anchor = MotionEvent.PointerCoords()

    fun dispatch(event: MotionEvent, next: (MotionEvent) -> Boolean): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            joinedId = MotionEvent.INVALID_POINTER_ID
            ignorePalms = false
            trailingPen = MotionEvent.INVALID_POINTER_ID
            state.reset()
        }
        // Compose cancels the AndroidView when pointer 0 changes tool type. If
        // fingers landed first, cancel their stream and give the nib its own
        // DOWN at the window, before hit testing. Never turn the palm tail into taps.
        val index = event.actionIndex
        // A two-finger pinch must see the incoming pen: the document undoes
        // its preview transform before accepting the first mapped sample.
        if (action == MotionEvent.ACTION_POINTER_DOWN && (event.pointerCount == 2 || ignorePalms) &&
            joinedId == MotionEvent.INVALID_POINTER_ID &&
            FingerDrawing.isPen(event, index) && !FingerDrawing.isPen(event, 0)) {
            if (!ignorePalms) {
                val cancel = MotionEvent.obtainNoHistory(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                try { next(cancel) } finally { cancel.recycle() }
            }
            joinedId = event.getPointerId(index)
            joinedAt = event.eventTime
            ignorePalms = true
        }
        if (!ignorePalms) {
            // A document pinch already owns a multi-touch stream. Keep its leading
            // finger stationary until pen-up if it would leave the nib at index 0.
            // Otherwise Compose detects a device switch and cancels the live stroke.
            if (trailingPen != MotionEvent.INVALID_POINTER_ID) return finishMixed(event, next)
            if (action == MotionEvent.ACTION_POINTER_UP && index == 0 && !FingerDrawing.isPen(event, 0) &&
                FingerDrawing.isPen(event, 1)) {
                event.getPointerProperties(0, palm)
                event.getPointerCoords(0, anchor)
                trailingPen = event.getPointerId(1)
                return true
            }
            return pressureDispatch(event, next)
        }
        val pointer = event.findPointerIndex(joinedId)
        if (pointer < 0) return true
        val nibAction = when (action) {
            MotionEvent.ACTION_POINTER_DOWN -> if (index == pointer) MotionEvent.ACTION_DOWN else return true
            MotionEvent.ACTION_POINTER_UP -> if (index == pointer) MotionEvent.ACTION_UP else return true
            else -> action
        }
        if (nibAction == MotionEvent.ACTION_UP || nibAction == MotionEvent.ACTION_CANCEL) joinedId = MotionEvent.INVALID_POINTER_ID
        // In the common case after the palm lifts we can pass the original single pointer.
        if (event.pointerCount == 1) return pressureDispatch(event, next)
        val props = MotionEvent.PointerProperties().also { event.getPointerProperties(pointer, it) }
        val coords = arrayOf(MotionEvent.PointerCoords())
        val history = if (nibAction == MotionEvent.ACTION_MOVE) event.historySize else 0
        fun copySample(i: Int): Long {
            if (i == history) {
                event.getPointerCoords(pointer, coords[0])
                return event.eventTime
            }
            event.getHistoricalPointerCoords(pointer, i, coords[0])
            return event.getHistoricalEventTime(i)
        }
        val nib = MotionEvent.obtain(joinedAt, copySample(0), nibAction, 1, arrayOf(props), coords,
            event.metaState, event.buttonState, event.xPrecision, event.yPrecision, event.deviceId,
            event.edgeFlags, event.source, event.flags)
        try {
            for (i in 1..history) nib.addBatch(copySample(i), coords, event.metaState)
            return pressureDispatch(nib, next)
        } finally { nib.recycle() }
    }

    // Only the two contacts already seen by the document survive this handoff.
    // Any new palm contacts are ignored until the nib ends or is cancelled.
    private fun finishMixed(event: MotionEvent, next: (MotionEvent) -> Boolean): Boolean {
        val pointer = event.findPointerIndex(trailingPen)
        val action = event.actionMasked
        val cancel = action == MotionEvent.ACTION_CANCEL || pointer < 0
        val up = action == MotionEvent.ACTION_UP ||
            (action == MotionEvent.ACTION_POINTER_UP && event.actionIndex == pointer)
        if (!up && !cancel && action != MotionEvent.ACTION_MOVE) return true
        if (up || cancel) {
            trailingPen = MotionEvent.INVALID_POINTER_ID
            ignorePalms = true
        }
        val nib = MotionEvent.PointerProperties().also { event.getPointerProperties(pointer.coerceAtLeast(0), it) }
        val coords = arrayOf(anchor, MotionEvent.PointerCoords())
        val history = if (action == MotionEvent.ACTION_MOVE && !cancel) event.historySize else 0
        fun sample(i: Int): Long {
            if (i == history) {
                event.getPointerCoords(pointer.coerceAtLeast(0), coords[1])
                return event.eventTime
            }
            event.getHistoricalPointerCoords(pointer, i, coords[1])
            return event.getHistoricalEventTime(i)
        }
        val mixedAction = when {
            cancel -> MotionEvent.ACTION_CANCEL
            up -> MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            else -> MotionEvent.ACTION_MOVE
        }
        val mixed = MotionEvent.obtain(event.downTime, sample(0), mixedAction, 2, arrayOf(palm, nib),
            coords, event.metaState, event.buttonState, event.xPrecision, event.yPrecision, event.deviceId,
            event.edgeFlags, event.source, event.flags)
        try {
            for (i in 1..history) mixed.addBatch(sample(i), coords, event.metaState)
            next(mixed)
        } finally { mixed.recycle() }
        if (up && !cancel) {
            val end = MotionEvent.obtain(event.downTime, event.eventTime, MotionEvent.ACTION_UP, 1,
                arrayOf(palm), arrayOf(anchor), event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
                event.deviceId, event.edgeFlags, event.source, 0)
            try { next(end) } finally { end.recycle() }
        }
        return true
    }

    private fun pressureDispatch(event: MotionEvent, next: (MotionEvent) -> Boolean): Boolean {
        val tool = event.getToolType(0)
        val pen = tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER
        if (!pen || event.pointerCount > 1) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) state.reset()
            return next(event)
        }
        val threshold = thresholdProvider()
        if (event.actionMasked == MotionEvent.ACTION_MOVE && !state.engaged && event.historySize > 0) {
            // A short initial stroke can be entirely inside a batched MOVE.
            // Route the first firm sample as DOWN and the rest in time order.
            val props = MotionEvent.PointerProperties().also { event.getPointerProperties(0, it) }
            val coords = MotionEvent.PointerCoords()
            for (i in 0 until event.historySize) {
                event.getHistoricalPointerCoords(0, i, coords)
                val action = when (state.onMove(coords.pressure, threshold)) {
                    PenFilterDecision.Drop -> continue
                    PenFilterDecision.SynthesizeDown -> MotionEvent.ACTION_DOWN
                    PenFilterDecision.Pass -> MotionEvent.ACTION_MOVE
                }
                val sample = MotionEvent.obtain(event.downTime, event.getHistoricalEventTime(i), action, 1,
                    arrayOf(props), arrayOf(coords), event.metaState, event.buttonState, event.xPrecision,
                    event.yPrecision, event.deviceId, event.edgeFlags, event.source, event.flags)
                try { next(sample) } finally { sample.recycle() }
            }
            val tail = MotionEvent.obtainNoHistory(event)
            return try { pressureDispatch(tail, next) } finally { tail.recycle() }
        }
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> when (state.onDown(event.pressure, threshold)) {
                PenFilterDecision.Pass -> next(event)
                else -> true
            }
            MotionEvent.ACTION_MOVE -> when (state.onMove(event.pressure, threshold)) {
                PenFilterDecision.Pass -> next(event)
                PenFilterDecision.SynthesizeDown -> {
                    val press = MotionEvent.obtain(event)
                    press.setAction(MotionEvent.ACTION_DOWN)
                    try { next(press) } finally { press.recycle() }
                }
                PenFilterDecision.Drop -> true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> when (state.onUpOrCancel()) {
                PenFilterDecision.Pass -> next(event)
                else -> true
            }
            else -> next(event)
        }
    }
}

/** The app-wide pen settings, opened from Preferences and from the reader. Same options as the notebook's Pressure panel. */
@Composable
internal fun GlobalPenSettingsDialog(onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember { context.getSharedPreferences("editor", Context.MODE_PRIVATE) }
    var threshold by remember { mutableFloatStateOf(preferences.getFloat("threshold", pressureProfiles[1].threshold)) }
    var pressureEnabled by remember { mutableStateOf(preferences.getBoolean("pressureCurveEnabled", true)) }
    var pressureCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Pressure, defaultPressureCurve)) }
    var velocityEnabled by remember { mutableStateOf(preferences.getBoolean("velocityCurveEnabled", false)) }
    var velocityCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Velocity, defaultVelocityCurve, velocityEnabled)) }
    var tiltEnabled by remember { mutableStateOf(preferences.getBoolean("tiltCurveEnabled", false)) }
    var tiltCurve by remember { mutableStateOf(preferences.loadResponseCurve(CurveChannel.Tilt, defaultTiltCurve, tiltEnabled)) }
    var profileName by remember { mutableStateOf(preferences.getString("profile", "Balanced") ?: "Balanced") }
    fun save() {
        preferences.edit().putFloat("threshold", threshold).putString("profile", profileName)
            .putBoolean("pressureCurveEnabled", pressureEnabled).putResponseCurve(CurveChannel.Pressure, pressureCurve)
            .putBoolean("velocityCurveEnabled", velocityEnabled).putResponseCurve(CurveChannel.Velocity, velocityCurve)
            .putBoolean("tiltCurveEnabled", tiltEnabled).putResponseCurve(CurveChannel.Tilt, tiltCurve).apply()
    }
    PressureDialog(threshold, profileName, pressureEnabled, pressureCurve, velocityEnabled, velocityCurve, tiltEnabled, tiltCurve,
        onProfile = { profileName = it.name; threshold = it.threshold; save() },
        onThreshold = { threshold = it; profileName = pressureProfiles.firstOrNull { p -> abs(p.threshold - it) < .005f }?.name ?: "Custom"; save() },
        onPressureEnabled = { pressureEnabled = it; save() }, onPressureCurve = { pressureCurve = it; save() },
        onVelocityEnabled = { velocityEnabled = it; save() }, onVelocityCurve = { velocityCurve = it; save() },
        onTiltEnabled = { tiltEnabled = it; save() }, onTiltCurve = { tiltCurve = it; save() },
        onDismiss = onDismiss)
}
