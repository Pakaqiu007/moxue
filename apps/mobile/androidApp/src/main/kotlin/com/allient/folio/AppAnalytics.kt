package com.allient.folio

import android.app.Activity
import android.content.Context

/**
 * Telemetry and crash reporting are permanently disabled in Moxue.
 * Kept as a zero-overhead no-op facade so call sites stay clean and offline-first.
 */
object AppAnalytics {
    val collecting: Boolean = false
    val choicePending: Boolean = false

    fun init(context: Context) {}
    fun needsChoice(): Boolean = false
    fun isEnabled(): Boolean = false
    fun setEnabled(enabled: Boolean) {}
    fun recordError(error: Throwable, where: String) {}
    fun recordFailure(error: Throwable, where: String) {}
    fun screen(name: String) {}
    fun windowMode(activity: Activity) {}
    fun event(name: String, vararg params: Pair<String, Any>) {}
}

/** Kept for error sanitization tests: strips original message and cause, preserving type and stack only. */
internal class HandledFailure(error: Throwable) : Exception(error.javaClass.name) {
    init { stackTrace = error.stackTrace }
}
