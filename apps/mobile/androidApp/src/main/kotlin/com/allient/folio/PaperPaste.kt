package com.allient.folio

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.RectF
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun RectF.asBox() = Rect(left, top, right, bottom)

/** Wrap Chinese and long unbroken words too. Keep style, id, alignment and transformation. */
internal fun InkText.wrapForPaper(maxWidth: Float): InkText {
    val words = wrapCoachPlain(text, maxWidth) { HandwritingLayout.width(it, this) }
    val widest = words.lineSequence().maxOf { HandwritingLayout.width(it, this) }
    return copy(text = words, boxWidth = (widest + .02f).coerceIn(.08f, 1f))
}

internal fun InkCanvasView.keepTextOnPaper(t: InkText): InkText {
    if (infiniteCanvas || width <= 0 || documentHeight <= 0) return t
    val box = textPageBounds(t)
    fun adjust(low: Float, high: Float) = 0f.coerceIn(minOf(-low, 1f - high), maxOf(-low, 1f - high))
    return t.copy(x = (t.x + adjust(box.left / width, box.right / width)).coerceIn(0f, 1f),
        y = (t.y + adjust(box.top / documentHeight, box.bottom / documentHeight)).coerceIn(0f, 1f))
}

/** The only system input accepted is explicit text or an image stream. Never coerce arbitrary
 * URIs to text (which opens the provider), start clip intents or persist a content URI. */
internal data class PaperClip(val image: Uri?, val text: String?)

internal fun paperClip(data: ClipData?): PaperClip {
    var text: String? = null
    var image: Uri? = null
    if (data != null) for (i in 0 until data.itemCount) {
        val item = data.getItemAt(i)
        if (text == null) text = item.text?.takeIf { it.isNotBlank() }?.toString()
        if (image == null) image = item.uri?.takeIf {
            it.scheme == "content" && !it.authority.isNullOrEmpty() &&
                (data.description.hasMimeType("image/*") || item.text == null)
        }
    }
    return PaperClip(image, text)
}

/** A fresh, app-owned copy using the same import limits, decode checks and EXIF handling as
 * inserting a picture. fitPicture's default reference page has height/width 1.6. */
internal fun NotebookFiles.copyPaperImage(uri: Uri, pageShape: Float, viewport: VisiblePaperViewport = VisiblePaperViewport(pageShape = pageShape)): InkImage {
    require(uri.scheme == "content")
    val fitted = importImages(uri).single().images.single()
    return ImageStickerEngine.fitted(fitted, viewport)
}

internal fun InkCanvasView.pasteCopies(
    page: NotebookPage, layer: String, source: ObjectClipboard, point: Offset,
): ObjectClipboard {
    fun unit(r: RectF) = Rect(r.left / width, r.top / documentHeight, r.right / width, r.bottom / documentHeight)
    val z = PageOrder.objects(page, layer).map { PageOrder.z(it) }.filter { it < PageOrder.INK }
        .maxOrNull()?.let { (it + PageOrder.INK) * .5f } ?: 0f
    return source.atPaperPoint(layer, z, point, infiniteCanvas,
        textBox = { unit(textPageBounds(it)) },
        imageBox = { unit(imagePageBounds(it)) })
}

internal fun NotebookPage.withPaperCopies(copies: ObjectClipboard) = copy(
    texts = texts + copies.texts, images = images + copies.images,
    strokes = strokes + copies.strokes, blocks = blocks + copies.blocks,
)

private fun InkCanvasView.selectCopies(copies: ObjectClipboard) {
    when {
        copies.size == 1 && copies.texts.isNotEmpty() -> selectObject(copies.texts.single().id, true, fromFinger = true)
        copies.size == 1 && copies.images.isNotEmpty() -> selectObject(copies.images.single().id, false, fromFinger = true)
        else -> selectGroupIds(GroupMembers(copies.strokes.map { it.id }.toSet(),
            copies.texts.map { it.id }.toSet(), copies.images.map { it.id }.toSet(), copies.blocks.map { it.id }.toSet()), fromPaper = true)
    }
}

internal fun InkCanvasView.bindPaperPaste(
    scope: CoroutineScope, files: NotebookFiles, pageId: String,
    local: () -> ObjectClipboard, current: () -> NotebookPage?, save: (NotebookPage) -> Unit,
    readSystem: () -> ClipData? = { context.getSystemService(ClipboardManager::class.java)?.primaryClip },
) {
    paperTouch.onPaste = paste@{ point, system ->
        fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        val layer = activeLayerId
        fun target(): NotebookPage? {
            val page = current()
            if (!isAttachedToWindow || page?.id != pageId || width <= 0 || documentHeight <= 0 ||
                writing || hasPendingEdits || paperTouch.grabbed || studying) {
                notice("页面已切换或正在编辑，请重新粘贴")
                return null
            }
            if (activeLayerId != layer || page.layers.none { it.id == layer && it.visible && !it.locked }) {
                notice(resources.getString(R.string.editor_error_choose_layer))
                return null
            }
            return page
        }
        val before = target() ?: return@paste
        fun insert(page: NotebookPage, source: ObjectClipboard) {
            val copies = pasteCopies(page, layer, source, point)
            if (copies.isEmpty()) { notice("没有可粘贴的内容"); return }
            save(page.withPaperCopies(copies))
            selectCopies(copies)
        }
        val copied = if (system) ObjectClipboard() else local()
        if (!copied.isEmpty()) {
            insert(before, copied)
            return@paste
        }
        val clip = try {
            paperClip(readSystem())
        } catch (_: Exception) {
            notice("无法读取剪贴板，请重新复制")
            return@paste
        }
        fun pasteText(page: NotebookPage) {
            val words = clip.text
            if (words == null) {
                notice(if (clip.image == null) "剪贴板中没有可粘贴的文字或图片" else "无法打开剪贴板图片，请重新复制")
                return
            }
            if (words.length > 32_768) { notice("文字过长，请分段粘贴"); return }
            val base = InkText(text = words.replace("\r\n", "\n").replace('\r', '\n'), size = 18f,
                color = page.inkAt(point.x, point.y, pageShape, 0xFF252525.toInt()))
            var text = base.wrapForPaper(.68f)
            if (!infiniteCanvas && textPageBounds(text).height() > documentHeight) {
                text = base.copy(size = 12f).wrapForPaper(.90f)
                if (textPageBounds(text).height() > documentHeight) { notice("一页放不下这些文字，请分段粘贴"); return }
            }
            insert(page, ObjectClipboard(texts = listOf(text)))
        }
        val uri = clip.image
        if (uri == null) {
            pasteText(before)
            return@paste
        }
        val aspect = pageShape
        val viewport = resolveVisiblePaperViewport(this, infiniteCanvas)
        scope.launch {
            var imported: InkImage? = null
            try {
                try {
                    withContext(Dispatchers.IO) { imported = files.copyPaperImage(uri, aspect, viewport) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    target()?.let(::pasteText)
                    return@launch
                }
                val page = target() ?: return@launch
                val image = imported ?: return@launch
                // Hand ownership to the notebook before saving. An interrupted import only
                // cleans up its own newly allocated file, never a shared in-app copy.
                imported = null
                insert(page, ObjectClipboard(images = listOf(image)))
            } finally {
                imported?.let { File(it.path).delete() }
            }
        }
    }
}
