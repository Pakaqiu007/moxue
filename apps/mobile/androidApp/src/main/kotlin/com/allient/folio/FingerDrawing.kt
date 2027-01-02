package com.allient.folio

import android.content.SharedPreferences
import android.view.MotionEvent

/** "Write with finger", shared by notebooks and the PDF reader and stored in the `editor` preferences. */
internal object FingerDrawing {
    const val KEY = "fingerDrawing"
    /** Finger strokes that ended this long before the pen touched are taken back as palm marks, if small. */
    const val PALM_UNDO_MS = 500L
    /** "Small" for those palm marks: both sides under this many dp. */
    const val PALM_MARK_DP = 48f

    // A missing preference means navigation. V9 may have written true automatically,
    // so never infer consent to turn it off from a stylus event.
    fun read(preferences: SharedPreferences): Boolean = preferences.getBoolean(KEY, false)

    fun choose(preferences: SharedPreferences, enabled: Boolean) {
        preferences.edit().putBoolean(KEY, enabled).apply()
    }

    fun isPen(event: MotionEvent, index: Int): Boolean =
        event.getToolType(index).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
}
