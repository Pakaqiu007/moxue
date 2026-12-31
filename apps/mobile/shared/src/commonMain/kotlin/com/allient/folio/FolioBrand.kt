package com.allient.folio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import knotes.shared.generated.resources.Res
import knotes.shared.generated.resources.allient_logo
import knotes.shared.generated.resources.folio_icon_primary
import knotes.shared.generated.resources.folio_symbol
import knotes.shared.generated.resources.geist_bold
import knotes.shared.generated.resources.geist_medium
import knotes.shared.generated.resources.geist_regular
import knotes.shared.generated.resources.geist_semibold
import org.jetbrains.compose.resources.Font
import org.jetbrains.compose.resources.painterResource

/**
 * Folio brand kit v1.0 (packages/brand): the fixed brand colours, type and marks. The chrome colours the older code
 * reads from here follow the theme: they are [FolioColors] under their brand names, kept so existing code does not change.
 */
object FolioBrand {
    val Sage = Color(0xFF2F7A68)
    val FoldMint = Color(0xFFC7E3D8)
    /** Moxue ("墨框视界") brand palette: matte warm charcoal, paper ivory, vermilion viewfinder accent, muted stone. */
    val MoxueCharcoal = Color(0xFF16171A)
    val MoxueIvory = Color(0xFFF4F1EA)
    val MoxueVermilion = Color(0xFFE04F2E)
    val MoxueMuted = Color(0xFF9A9892)
    /** The "Made at Allient" badge, light in both themes as in the README: its logo is dark. */
    val BadgeLabel = Color(0xFFE4E7EB)
    val BadgeText = Color(0xFF4B5563)
    val BadgeLogo = Color(0xFFF3F4F6)
    val Ink: Color get() = FolioColors.Ink
    val Cream: Color get() = FolioColors.Sidebar
    val SageSoft: Color get() = FolioColors.AccentSoft
    /** Lighter cream for large app backgrounds, so white paper and cards still stand out. */
    val Paper: Color get() = FolioColors.Background
    val Muted: Color get() = FolioColors.Muted
    val Hairline: Color get() = FolioColors.Hairline
    val Surface: Color get() = FolioColors.Surface
    val Line: Color get() = FolioColors.Line
}

/** Geist (SIL Open Font License, composeResources/files/geist-OFL.txt). */
@Composable
fun folioFontFamily(): FontFamily = FontFamily(
    Font(Res.font.geist_regular, FontWeight.Normal),
    Font(Res.font.geist_medium, FontWeight.Medium),
    Font(Res.font.geist_semibold, FontWeight.SemiBold),
    Font(Res.font.geist_bold, FontWeight.Bold),
)

@Composable
fun folioTypography(): Typography {
    val family = folioFontFamily()
    return remember(family) {
        val base = Typography()
        fun TextStyle.geist() = copy(fontFamily = family)
        Typography(
            displayLarge = base.displayLarge.geist(), displayMedium = base.displayMedium.geist(), displaySmall = base.displaySmall.geist(),
            headlineLarge = base.headlineLarge.geist(), headlineMedium = base.headlineMedium.geist(), headlineSmall = base.headlineSmall.geist(),
            titleLarge = base.titleLarge.geist(), titleMedium = base.titleMedium.geist(), titleSmall = base.titleSmall.geist(),
            bodyLarge = base.bodyLarge.geist(), bodyMedium = base.bodyMedium.geist(), bodySmall = base.bodySmall.geist(),
            labelLarge = base.labelLarge.geist(), labelMedium = base.labelMedium.geist(), labelSmall = base.labelSmall.geist(),
        )
    }
}

/** Exact Scheme 1 "墨框视界" foreground vector paths on a 108×108 viewport (matching `ic_launcher_foreground.xml`). */
internal const val MOXUE_VIEWPORT = 108f
internal const val MOXUE_TOP_LEFT_BRACKET = "M32.2,32.2 L51.0,32.2 L51.0,35.4 L35.4,35.4 L35.4,51.0 L32.2,51.0 Z"
internal const val MOXUE_BOTTOM_RIGHT_BRACKET = "M75.8,75.8 L57.0,75.8 L57.0,72.6 L72.6,72.6 L72.6,57.0 L75.8,57.0 Z"
internal const val MOXUE_S_STROKE = "M32.6,68.0 C40.4,67.8 43.2,62.2 48.5,54.0 C54.2,45.2 57.2,35.0 67.8,34.4 L75.4,40.0 C67.6,40.2 64.8,45.8 59.5,54.0 C53.8,62.8 50.8,73.0 40.2,73.6 Z"

@Composable
private fun MoxueMarkBadge(modifier: Modifier = Modifier, cornerFraction: Float = 0.24f) {
    val topLeft = remember { PathParser().parsePathString(MOXUE_TOP_LEFT_BRACKET).toPath() }
    val bottomRight = remember { PathParser().parsePathString(MOXUE_BOTTOM_RIGHT_BRACKET).toPath() }
    val stroke = remember { PathParser().parsePathString(MOXUE_S_STROKE).toPath() }
    val shape = RoundedCornerShape((cornerFraction * 100f).toInt().coerceIn(8, 50))
    Canvas(
        modifier
            .clip(shape)
            .background(FolioBrand.MoxueCharcoal)
            .semantics { contentDescription = "墨学" },
    ) {
        val side = minOf(size.width, size.height)
        // Frame the 66/108 active zone cleanly inside the badge.
        val zoom = side / 72f
        val offsetX = (size.width - MOXUE_VIEWPORT * zoom) / 2f
        val offsetY = (size.height - MOXUE_VIEWPORT * zoom) / 2f
        withTransform({
            translate(offsetX, offsetY)
            scale(zoom, zoom, Offset.Zero)
        }) {
            drawPath(topLeft, FolioBrand.MoxueIvory)
            drawPath(bottomRight, FolioBrand.MoxueVermilion)
            drawPath(stroke, FolioBrand.MoxueIvory)
        }
    }
}

/** Moxue ("墨框视界") compact brand mark shown beside the app title in navigation chrome. */
@Composable
fun FolioSymbol(modifier: Modifier = Modifier, color: Color = FolioBrand.Sage) =
    MoxueMarkBadge(modifier, cornerFraction = 0.26f)

/** Primary Moxue ("墨框视界") app emblem for About and large brand surfaces. */
@Composable
fun FolioIcon(modifier: Modifier = Modifier) =
    MoxueMarkBadge(modifier, cornerFraction = 0.22f)

/** Allient wordmark (the company that maintains Folio), as shown in About. */
@Composable
fun AllientLogo(modifier: Modifier = Modifier) = Image(painterResource(Res.drawable.allient_logo), "Allient", modifier)
