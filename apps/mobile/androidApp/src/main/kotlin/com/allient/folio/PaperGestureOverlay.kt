package com.allient.folio

import android.graphics.RectF
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/** Limit touch interception to this pane. Never cover the editor's toolbar with an AndroidView. */
@Composable
internal fun PaperGestureOverlay(window: RectF, content: @Composable BoxScope.() -> Unit) {
    var origin by remember { mutableStateOf<Offset?>(null) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInWindow() }) {
        val at = origin ?: return@Box
        val density = LocalDensity.current
        Box(Modifier.absoluteOffset { IntOffset((window.left - at.x).roundToInt(), (window.top - at.y).roundToInt()) }
            .size(with(density) { window.width().toDp() }, with(density) { window.height().toDp() })
            .clipToBounds(), content = content)
    }
}
