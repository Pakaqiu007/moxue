package com.allient.folio

import android.content.Context
import android.net.Uri
import java.io.File

/** Called on the same serial dispatcher as normal course imports. No font or language downloads. */
internal fun resourceNotebook(context: Context, name: String, file: File): Notebook {
    val files = NotebookFiles(context)
    val uri = Uri.fromFile(file)
    val title = DocumentTitles.clean(name, "学习资料")
    val ext = ResourceFiles.ext(name)
    val now = System.currentTimeMillis()
    return when (ext) {
        "pdf", "docx", "pptx" -> {
            val pages = if (ext == "pdf") files.importPdfPages(uri)
                else files.importOfficePages(uri, if (ext == "docx") OfficeRenderer.Kind.Docx else OfficeRenderer.Kind.Pptx,
                    allowFontDownload = false)
            Notebook(title = title, pages = pages.pages, pageAspect = pages.pageAspect, updatedAt = now, createdAt = now, openedAt = now).also { note ->
                if (pages.outlines.isNotEmpty()) NotebookOutlineStore.savePdfOutlines(context, note.id, pages.outlines)
            }
        }
        "doc", "ppt" -> Notebook(title = title, pages = files.importLegacyOfficePages(uri, ext == "ppt"), updatedAt = now, createdAt = now, openedAt = now)
        "txt", "md" -> {
            resourceCheck(file.length() <= 1_500_000, "文本较长，请分章节开写")
            val text = file.readBytes().decodeToString(throwOnInvalidSequence = true)
            resourceCheck(text.isNotBlank() && text.count { it == '\n' } < 10000, "请检查文本内容或分章节开写")
            Notebook(title = title, pages = files.resourceTextPages(text), updatedAt = now, createdAt = now, openedAt = now)
        }
        "png", "jpg", "jpeg", "webp" -> {
            resourceCheck(file.length() <= 20L shl 20, "开写的图片请控制在 20 MiB 以内")
            Notebook(title = title, pages = files.importImages(uri), updatedAt = now, createdAt = now, openedAt = now)
        }
        else -> throw ResourceProblem("此文件暂不支持开写")
    }.also { resourceCheck(it.pages.isNotEmpty(), "没有找到可开写的页面") }
}
