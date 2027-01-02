package com.allient.folio

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min

/** Upright (EXIF-corrected) pixel dimensions of an image. */
internal data class ImagePixelSize(
    val widthPx: Int,
    val heightPx: Int,
) {
    val aspectRatio: Float
        get() = widthPx.coerceAtLeast(1).toFloat() / heightPx.coerceAtLeast(1).toFloat()
}

/**
 * Visible slice of the active paper in normalized page coordinates, plus [pageShape] (`documentHeight / pageWidth`).
 * For [infiniteCanvas], coordinates are unbounded floats; for paged sheets they live in `0f..1f`.
 */
internal data class VisiblePaperViewport(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val pageShape: Float = 1.6f,
    val infiniteCanvas: Boolean = false,
)

/** Normalized page rectangle for an inserted [InkImage]. */
internal data class PlacedImageRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

internal const val DEFAULT_INSERT_IMAGE_MAX_WIDTH_FRACTION = 0.48f
internal const val DEFAULT_INSERT_IMAGE_MAX_HEIGHT_FRACTION = 0.52f

/**
 * Returns EXIF-corrected upright pixel dimensions. Swaps width and height for 90° / 270° rotations
 * so portrait camera photos are never squashed or rotated sideways on insertion.
 */
internal fun uprightImagePixelSize(
    rawWidth: Int,
    rawHeight: Int,
    rotationDegrees: Int,
): ImagePixelSize {
    val w = rawWidth.coerceAtLeast(1)
    val h = rawHeight.coerceAtLeast(1)
    val normalized = ((rotationDegrees % 360) + 360) % 360
    return if (normalized == 90 || normalized == 270) {
        ImagePixelSize(widthPx = h, heightPx = w)
    } else {
        ImagePixelSize(widthPx = w, heightPx = h)
    }
}

/**
 * Computes an aspect-preserving, moderately sized, viewport-centered normalized rectangle for
 * inserting a picture of [pixelSize] onto [viewport].
 *
 * On `InkCanvasView`, an `InkImage(width = w, height = h)` renders at physical pixel ratio
 * `(w * pageW) / (h * pageW * pageShape) = w / (h * pageShape)`.
 * Enforcing `h = w / (pixelAspect * pageShape)` guarantees 0% aspect-ratio distortion across
 * portrait pages, wide PDF pages, gap-expanded pages (`heightScale > 1`), and infinite whiteboards.
 */
internal fun computeCenteredImageRect(
    pixelSize: ImagePixelSize,
    viewport: VisiblePaperViewport,
    maxWidthFraction: Float = DEFAULT_INSERT_IMAGE_MAX_WIDTH_FRACTION,
    maxHeightFraction: Float = DEFAULT_INSERT_IMAGE_MAX_HEIGHT_FRACTION,
): PlacedImageRect {
    return ImageStickerEngine.place(pixelSize.aspectRatio, viewport, maxWidthFraction, maxHeightFraction)
}

/**
 * Computes the current visible paper viewport of [canvas], falling back cleanly when [canvas]
 * has not yet been laid out.
 */
internal fun resolveVisiblePaperViewport(
    canvas: InkCanvasView?,
    infiniteCanvas: Boolean,
    fallbackPageShape: Float = 1.6f,
    fallbackCenterX: Float = 0.5f,
    fallbackCenterY: Float = 0.5f,
): VisiblePaperViewport {
    val shape = (canvas?.pageShape?.takeIf { it.isFinite() && it > 0f } ?: fallbackPageShape)
    if (canvas == null || canvas.width <= 0 || canvas.height <= 0) {
        return if (infiniteCanvas) {
            VisiblePaperViewport(
                left = fallbackCenterX - 0.5f,
                top = fallbackCenterY - 0.5f,
                right = fallbackCenterX + 0.5f,
                bottom = fallbackCenterY + 0.5f,
                pageShape = shape,
                infiniteCanvas = true,
            )
        } else {
            VisiblePaperViewport(0f, 0f, 1f, 1f, pageShape = shape, infiniteCanvas = false)
        }
    }
    val localRect = Rect()
    val hasVisible = canvas.getLocalVisibleRect(localRect) && localRect.width() > 0 && localRect.height() > 0
    val leftPx = if (hasVisible) localRect.left.toFloat() else 0f
    val topPx = if (hasVisible) localRect.top.toFloat() else 0f
    val rightPx = if (hasVisible) localRect.right.toFloat() else canvas.width.toFloat()
    val bottomPx = if (hasVisible) localRect.bottom.toFloat() else canvas.height.toFloat()

    val tl = canvas.pagePoint(leftPx, topPx)
    val br = canvas.pagePoint(rightPx, bottomPx)
    val rawLeft = min(tl.x, br.x)
    val rawRight = max(tl.x, br.x)
    val rawTop = min(tl.y, br.y)
    val rawBottom = max(tl.y, br.y)
    return if (infiniteCanvas) {
        VisiblePaperViewport(rawLeft, rawTop, rawRight, rawBottom, pageShape = shape, infiniteCanvas = true)
    } else {
        val clampedL = rawLeft.coerceIn(0f, 1f)
        val clampedR = rawRight.coerceIn(0f, 1f)
        val clampedT = rawTop.coerceIn(0f, 1f)
        val clampedB = rawBottom.coerceIn(0f, 1f)
        if (clampedR <= clampedL || clampedB <= clampedT) {
            VisiblePaperViewport(0f, 0f, 1f, 1f, pageShape = shape, infiniteCanvas = false)
        } else {
            VisiblePaperViewport(clampedL, clampedT, clampedR, clampedB, pageShape = shape, infiniteCanvas = false)
        }
    }
}
