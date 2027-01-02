package com.allient.folio

import androidx.compose.runtime.staticCompositionLocalOf

object FolioLinks {
    const val GITHUB = "https://github.com/Pakaqiu007/moxue"
    const val ISSUES = "$GITHUB/issues"
    const val LICENSE = "$GITHUB/blob/HEAD/NOTICE.md"
}

val LocalCheckUpdates = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Opens a page inside the app (Android provides a Custom Tab). Null falls back to the platform's link handler. */
val LocalInAppBrowser = staticCompositionLocalOf<((String) -> Unit)?> { null }
