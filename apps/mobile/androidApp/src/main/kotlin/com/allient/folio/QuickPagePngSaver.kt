package com.allient.folio

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val QUICK_PNG_ALBUM = "墨学"
internal val QUICK_PNG_RELATIVE_PATH: String = "${Environment.DIRECTORY_PICTURES}/$QUICK_PNG_ALBUM"

internal data class QuickPngSaveResult(
    val fileName: String,
    val relativePath: String,
    val pageNumber: Int,
    val uriString: String,
)

/** Builds a clean, collision-free gallery filename like `线性代数_第3页_20270102_201530_123.png`. */
internal fun quickPngFileName(
    noteTitle: String,
    pageNumber: Int,
    timestampMillis: Long = System.currentTimeMillis(),
): String {
    val sanitized = noteTitle
        .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]+"), "_")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '.', '_')
        .take(48)
        .ifBlank { "墨学笔记" }
    val page = pageNumber.coerceAtLeast(1)
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestampMillis))
    return "${sanitized}_第${page}页_${stamp}.png"
}

/**
 * Renders [page] (PDF background + ink + images + texts + blocks) directly into `Pictures/墨学`
 * without ever launching SAF's directory picker.
 */
internal fun savePagePngSilently(
    context: Context,
    files: NotebookFiles,
    note: Notebook,
    page: NotebookPage,
    pageIndex: Int,
    timestampMillis: Long = System.currentTimeMillis(),
): QuickPngSaveResult {
    val pageNumber = pageIndex.coerceAtLeast(0) + 1
    val fileName = quickPngFileName(note.title, pageNumber, timestampMillis)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, QUICK_PNG_RELATIVE_PATH)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法创建相册图片条目")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                files.writePng(note, page, out)
                out.flush()
            } ?: throw IOException("无法打开相册输出流")
            val ready = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
            return QuickPngSaveResult(
                fileName = fileName,
                relativePath = QUICK_PNG_RELATIVE_PATH,
                pageNumber = pageNumber,
                uriString = uri.toString(),
            )
        } catch (error: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }

    @Suppress("DEPRECATION")
    val publicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), QUICK_PNG_ALBUM)
    val dir = if ((publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
        publicDir
    } else {
        File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, QUICK_PNG_ALBUM).apply { mkdirs() }
    }
    val dest = File(dir, fileName)
    val tmp = File(dir, "$fileName.part")
    try {
        tmp.outputStream().use { out ->
            files.writePng(note, page, out)
            out.flush()
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf("image/png"), null)
        return QuickPngSaveResult(
            fileName = fileName,
            relativePath = QUICK_PNG_RELATIVE_PATH,
            pageNumber = pageNumber,
            uriString = dest.toURI().toString(),
        )
    } catch (error: Throwable) {
        tmp.delete()
        dest.delete()
        throw error
    }
}
