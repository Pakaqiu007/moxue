package com.allient.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Moxue ("墨框视界") seamless launch handoff screen.
 *
 * On Android 12+, the OS plays `avd_splash_moxue.xml` on the hardware RenderThread. Rather than
 * replaying the stroke animation from 0% on a busy cold-start UI thread, this view renders the
 * already-settled Scheme 1 emblem from cached vector paths on the exact `#16171A` matte charcoal
 * backdrop, holds only a brief settle floor while the library finishes loading, and hands off via
 * a GPU-composited fade + scale in `MainActivity`.
 */
@Composable
fun FolioLoading(message: String, modifier: Modifier = Modifier, animated: Boolean = true, onFinished: () -> Unit = {}) {
    val finished = rememberUpdatedState(onFinished)
    val topLeftBracket = remember { PathParser().parsePathString(MOXUE_TOP_LEFT_BRACKET).toPath() }
    val bottomRightBracket = remember { PathParser().parsePathString(MOXUE_BOTTOM_RIGHT_BRACKET).toPath() }
    val strokeShape = remember { PathParser().parsePathString(MOXUE_S_STROKE).toPath() }

    LaunchedEffect(animated) {
        if (animated) delay(SETTLE_MS)
        finished.value()
    }

    Column(
        modifier
            .fillMaxSize()
            .background(FolioBrand.MoxueCharcoal)
            .testTag("moxue-splash-screen")
            .semantics { contentDescription = message },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Canvas(Modifier.size(168.dp)) {
            val scale = size.width / MOXUE_VIEWPORT
            withTransform({ scale(scale, scale, Offset.Zero) }) {
                drawPath(topLeftBracket, FolioBrand.MoxueIvory)
                drawPath(bottomRightBracket, FolioBrand.MoxueVermilion)
                drawPath(strokeShape, FolioBrand.MoxueIvory)
            }
        }
        Text(
            text = "墨学",
            modifier = Modifier.padding(top = 6.dp),
            fontSize = 22.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 4.sp,
            color = FolioBrand.MoxueIvory,
        )
    }
}

private const val SETTLE_MS = 120L
