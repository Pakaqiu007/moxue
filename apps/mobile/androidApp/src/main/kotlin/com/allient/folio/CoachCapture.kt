package com.allient.folio

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** The Compose pane clips a scrolling AndroidView independently of the Android view hierarchy.
 * Keep all intersections in window pixels until the final inverse paper transform. */
internal class CoachPane(
    val view: InkCanvasView,
    val page: NotebookPage,
    val side: Boolean,
    val origin: Offset,
    val size: IntSize,
) {
    fun frame(): CoachFrame? {
        if (size.width <= 0 || size.height <= 0 || !origin.x.isFinite() || !origin.y.isFinite() ||
            !view.isAttachedToWindow || !view.isShown || view.width <= 0 || view.height <= 0 ||
            view.documentPreview?.zoom?.let { it > 0f } == true) return null
        val local = Rect()
        if (!view.getLocalVisibleRect(local) || local.isEmpty) return null
        val xy = IntArray(2)
        view.getLocationInWindow(xy)
        val x = xy[0].toFloat()
        val y = xy[1].toFloat()
        val paper = view.inkViewport(x,y)
        val pane = InkRect(origin.x,origin.y,origin.x + size.width,origin.y + size.height)
        val display = Rect()
        view.getWindowVisibleDisplayFrame(display)
        if (display.isEmpty) return null
        view.getLocationOnScreen(xy)
        display.offset(x.toInt() - xy[0],y.toInt() - xy[1])
        val pixels = pane.clip(InkRect(x+local.left,y+local.top,x+local.right,y+local.bottom))
            ?.clip(InkRect(display.left.toFloat(),display.top.toFloat(),display.right.toFloat(),display.bottom.toFloat()))
            ?: return null
        val raw = paper.document(pixels)
        val visible = if (view.infiniteCanvas) raw else raw.clip(InkRect(0f,0f,1f,1f)) ?: return null
        if (visible.width * paper.width < 8 || visible.height * paper.height < 8) return null
        return CoachFrame(paper,visible,view.pageShape)
    }
}

internal data class CoachFrame(val paper: InkViewport, val visible: InkRect, val aspect: Float) {
    fun resolve(box: InkRect?): AreaResolution {
        if (box == null) return AreaResolution.Ready(visible)
        val part = box.clip(visible)
        if (part == null || part.width * paper.width < 8 || part.height * paper.height < 8)
            return AreaResolution.Offscreen(box,visible)
        return AreaResolution.Ready(part)
    }

    fun selection(local: InkRect, origin: Offset): InkRect? {
        val doc = paper.document(InkRect(local.left+origin.x,local.top+origin.y,local.right+origin.x,local.bottom+origin.y))
        return doc.clip(visible)?.takeIf { it.width * paper.width >= 8 && it.height * paper.height >= 8 }
    }
}

/** The production transport calls dispatch from an IO thread after TLS setup, including on retry.
 * Read actual View geometry on the main thread, outside the tutor lock. A timeout fails closed. */
internal fun checkCoachFrame(check: () -> Boolean): Boolean {
    if (Looper.myLooper() == Looper.getMainLooper()) return check()
    val task = FutureTask { check() }
    if (!Handler(Looper.getMainLooper()).post(task)) return false
    return try {
        task.get(2, TimeUnit.SECONDS)
    } catch (_: Exception) {
        task.cancel(false)
        false
    }
}
