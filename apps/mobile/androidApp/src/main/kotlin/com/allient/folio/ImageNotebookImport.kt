package com.allient.folio

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Some providers return display order. Show the actual result and allow correction before copying. */
@Composable
internal fun ImageOrderDialog(uris: List<Uri>, cancel: () -> Unit, confirm: (List<Uri>) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val order = remember(uris) { uris.toMutableStateList() }
    val names by produceState<Map<Uri,String>>(emptyMap(), uris) {
        value = withContext(Dispatchers.IO) {
            uris.associateWith { uri ->
                try {
                    resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "图片"
                } catch (_: Exception) { "图片" }
            }
        }
    }
    fun swap(i: Int, j: Int) { val a = order[i]; order[i] = order[j]; order[j] = a }
    AlertDialog(onDismissRequest = cancel, title = { Text("多图导入为笔记") },
        text = {
            Column {
                Text("共 ${order.size} 张，每张一页。可调整页序。")
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    itemsIndexed(order) { i, uri ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${i + 1}    ${names[uri] ?: "图片"}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton({ swap(i, i - 1) }, enabled = i > 0) { Text("上移") }
                            TextButton({ swap(i, i + 1) }, enabled = i < order.lastIndex) { Text("下移") }
                        }
                    }
                }
            }
        }, dismissButton = { TextButton(cancel) { Text("取消") } },
        confirmButton = { Button({ confirm(order.toList()) }) { Text("导入") } })
}

internal data class ImageNotebookResult(val note: Notebook?, val skipped: List<Int>)

/** Square physical paper avoids the device-dependent aspect of a portrait notebook. */
internal fun <T> imageNotebook(inputs: List<T>, title: String, copy: (T) -> InkImage): ImageNotebookResult {
    val failed = mutableListOf<Int>()
    val pages = inputs.mapIndexedNotNull { i, uri ->
        try {
            val image = copy(uri)
            NotebookPage(layers = listOf(InkLayer("photo", "图片", locked = true), InkLayer("ink", "笔迹")),
                images = listOf(image.copy(layerId = "photo")))
        } catch (_: Exception) { failed.add(i + 1); null }
        catch (_: OutOfMemoryError) { failed.add(i + 1); null }
    }
    val note = if (pages.isEmpty()) null else Notebook(title = title, pages = pages, pageAspect = 1f,
        lastViewedPageId = pages.first().id, openedAt = System.currentTimeMillis())
    return ImageNotebookResult(note, failed)
}

internal fun NotebookFiles.copyNotebookPhoto(uri: Uri): InkImage {
    require(uri.scheme == "content")
    val source = File(copyAttachment(uri).path)
    try {
        val image = fitPicture(source.path, 1f)
        // Bounds alone can pass on a truncated file. Probe only one small sample at a time.
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(source.path, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 512) options.inSampleSize *= 2
        requireNotNull(android.graphics.BitmapFactory.decodeFile(source.path, options)).recycle()
        return image
    } catch (error: Throwable) {
        source.delete()
        throw error
    }
}
