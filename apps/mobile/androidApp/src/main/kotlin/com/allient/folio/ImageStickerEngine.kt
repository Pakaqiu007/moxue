package com.allient.folio

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/** Geometry is in page fractions except for gesture deltas, which are in unzoomed paper pixels. */
internal object ImageStickerEngine {
    const val MIN_CROP = .08f

    /** EXIF 5..8 include the two mirrored quarter turns. The store flips and rotates pixels once. */
    fun upright(width: Int, height: Int, orientation: Int): ImagePixelSize =
        uprightImagePixelSize(width, height, if (orientation in 5..8) 90 else orientation)

    fun place(
        aspect: Float, viewport: VisiblePaperViewport,
        maxWidth: Float = DEFAULT_INSERT_IMAGE_MAX_WIDTH_FRACTION,
        maxHeight: Float = DEFAULT_INSERT_IMAGE_MAX_HEIGHT_FRACTION,
    ): PlacedImageRect {
        val shape = viewport.pageShape.takeIf { it.isFinite() && it > 0f } ?: 1.6f
        val ratio = (aspect.takeIf { it.isFinite() && it > 0f } ?: 1f).toDouble() * shape
        fun span(a: Float, b: Float): Pair<Float, Float> {
            fun bound(x: Float) = if (viewport.infiniteCanvas) x else x.coerceIn(0f, 1f)
            val lo = bound(minOf(a, b))
            val hi = bound(maxOf(a, b))
            return if (lo.isFinite() && hi.isFinite() && hi > lo) lo to hi else 0f to 1f
        }
        val (l, r) = span(viewport.left, viewport.right)
        val (t, b) = span(viewport.top, viewport.bottom)
        val w = minOf((r - l).toDouble() * maxWidth.coerceIn(.48f, .52f),
            (b - t) * maxHeight.coerceIn(.50f, .55f) * ratio)
        val h = w / ratio
        return PlacedImageRect((l + (r - l - w) / 2).toFloat(), (t + (b - t - h) / 2).toFloat(),
            w.toFloat(), h.toFloat())
    }

    /** fitPicture uses a reference page of aspect 1.6. Explicit drag destinations retain their anchor. */
    fun fitted(image: InkImage, viewport: VisiblePaperViewport, anchor: Offset? = null): InkImage {
        val rect = place(image.width / (image.height * 1.6f), viewport)
        fun origin(center: Float, size: Float): Float {
            val start = center - size / 2
            return if (viewport.infiniteCanvas) start else start.coerceIn(0f, 1f - size)
        }
        return image.copy(x = anchor?.let { origin(it.x, rect.width) } ?: rect.x,
            y = anchor?.let { origin(it.y, rect.height) } ?: rect.y, width = rect.width, height = rect.height)
    }

    /** Handle order matches InkCanvasView. Delta is already unrotated by the view. */
    fun resize(image: InkImage, corner: Int, delta: Offset, page: Offset, minimum: Float, infinite: Boolean): InkImage {
        require(corner in 0..3)
        return image.resizedOnPaper(corner, delta, page, minimum, infinite)
    }

    fun source(image: InkImage) = Rect(image.cropLeft, image.cropTop, image.cropRight, image.cropBottom)

    /** Handles TL, TR, BR, BL, L, R, T, B in the displayed (unrotated, already flipped) frame.
     * Each MOVE is relative to DOWN. Negative deltas can reveal previously cropped pixels. */
    fun crop(image: InkImage, handle: Int, delta: Offset, page: Offset, infinite: Boolean = false): InkImage {
        require(handle in 0..7)
        if (delta == Offset.Zero || image.gaps.isNotEmpty()) return image
        val old = source(image)
        if (image.width <= 0f || image.height <= 0f || page.x <= 0f || page.y <= 0f) return image
        val dx = delta.x * old.width / (page.x * image.width)
        val dy = delta.y * old.height / (page.y * image.height)
        if (!dx.isFinite() || !dy.isFinite()) return image
        fun axis(lo: Float, hi: Float, change: Float, near: Boolean, far: Boolean, flip: Boolean): Pair<Float, Float> {
            val step = if (flip) -change else change
            // Float subtraction at the right/bottom edge can round 8% down by one ULP.
            val maxStart = (hi - MIN_CROP).let { if (hi - it < MIN_CROP) Math.nextDown(it) else it }
            val minEnd = (lo + MIN_CROP).let { if (it - lo < MIN_CROP) Math.nextUp(it) else it }
            return when {
                if (flip) far else near -> (lo + step).coerceIn(0f, maxStart.coerceAtLeast(0f)) to hi
                if (flip) near else far -> lo to (hi + step).coerceIn(minEnd.coerceAtMost(1f), 1f)
                else -> lo to hi
            }
        }
        val (l, r) = axis(old.left, old.right, dx, handle == 0 || handle == 3 || handle == 4,
            handle == 1 || handle == 2 || handle == 5, image.flipX)
        val (t, b) = axis(old.top, old.bottom, dy, handle == 0 || handle == 1 || handle == 6,
            handle == 2 || handle == 3 || handle == 7, image.flipY)
        return reframe(image, Rect(l, t, r, b), page, infinite)
    }

    fun reframe(image: InkImage, next: Rect, page: Offset, infinite: Boolean): InkImage {
        val old = source(image)
        if (next == old || image.gaps.isNotEmpty() || page.x <= 0 || page.y <= 0 ||
            next.left < 0f || next.top < 0f || next.right > 1f || next.bottom > 1f ||
            next.width !in .0799999f..1f || next.height !in .0799999f..1f) return image
        val fullW = image.width / old.width
        val fullH = image.height / old.height
        val shift = next.center - old.center
        val move = Offset(shift.x * fullW * page.x, shift.y * fullH * page.y)
            .turned(image.rotation, image.flipX, image.flipY)
        val w = next.width * fullW
        val h = next.height * fullH
        val x = image.x + (image.width - w) / 2 + move.x / page.x
        val y = image.y + (image.height - h) / 2 + move.y / page.y
        // Never clamp an anchor independently of the retained source pixels.
        if (!infinite && (x !in -1e-6f..1.000001f || y !in -1e-6f..1.000001f || w > 1.000001f || h > 1.000001f)) return image
        fun stored(v: Float) = if (infinite) v else v.coerceIn(0f, 1f)
        return image.copy(x = stored(x), y = stored(y), width = stored(w), height = stored(h),
            cropLeft = next.left, cropTop = next.top, cropRight = next.right, cropBottom = next.bottom)
    }
}

internal fun stickerDrop(view: InkCanvasView?, infinite: Boolean, pageShape: Float): ImageDrop {
    val v = resolveVisiblePaperViewport(view, infinite, pageShape.takeIf { it > 0f } ?: 1.6f)
    return ImageDrop((v.left + v.right) / 2, (v.top + v.bottom) / 2, 1 / v.pageShape, v)
}
