package com.allient.folio

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.PixelCopy
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.composables.icons.lucide.Check
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Monitor
import com.composables.icons.lucide.X
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val CAPTURE_TAG = "ScreenRectCapture"
private const val CAPTURE_MEDIA_SUBDIR = "media/captures"
private const val MIN_SELECTION_PX = 14f
private const val MAX_CLIPBOARD_EDGE = 2560

/**
 * Stable Compose `testTag` constants for the full-screen arbitrary-rectangle capture flow.
 */
internal object ScreenRectCaptureTags {
    const val OVERLAY = "screen-capture-overlay"
    const val CANVAS = "screen-capture-canvas"
    const val CONFIRM = "screen-capture-confirm"
    const val RESET = "screen-capture-reset"
    const val CROSS_APP = "screen-capture-cross-app"
    const val CLIPBOARD = "screen-capture-clipboard"
    const val CANCEL = "screen-capture-cancel"
}

/**
 * Origin of the bitmap currently displayed in [ScreenRectCaptureOverlay].
 */
internal enum class ScreenCaptureSource {
    InAppWindow,
    CrossAppProjection,
    Clipboard,
}

/**
 * Saved full-resolution screenshot asset stored under `filesDir/media/captures/`,
 * compatible with [InkImage], [NotebookImageStore], and `.folio` backup/export archives.
 */
internal data class SavedScreenCapture(
    val absolutePath: String,
    val widthPx: Int,
    val heightPx: Int,
)

private enum class CropDragHandle {
    NewRect,
    Move,
    TopLeft,
    TopRight,
    BottomLeft,
    BottomRight,
    Top,
    Bottom,
    Left,
    Right,
}

private tailrec fun Context.resolveCaptureActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.resolveCaptureActivity()
    else -> null
}

/**
 * Primary instant capture path (zero system dialog): captures the full [Activity.window] via
 * [PixelCopy] on Android 8.0+ (captures Compose UI, [InkCanvasView], split-view PDF/note,
 * WebView / Rain Classroom), with a software `decorView.draw` fallback.
 */
internal suspend fun captureActivityWindow(activity: Activity): Bitmap? {
    val window = activity.window ?: return null
    val decor = window.decorView
    val width = decor.width
    val height = decor.height
    if (width <= 0 || height <= 0) return null

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val copied = try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val result = requestWindowPixelCopy(window, bitmap)
            if (result == PixelCopy.SUCCESS) {
                bitmap
            } else {
                Log.w(CAPTURE_TAG, "PixelCopy returned status=$result, falling back to decorView.draw")
                bitmap.recycle()
                null
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(CAPTURE_TAG, "PixelCopy threw, falling back to decorView.draw", error)
            null
        }
        if (copied != null) return copied
    }

    return withContext(Dispatchers.Main.immediate) {
        runCatching {
            val fallback = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(fallback)
            decor.draw(canvas)
            fallback
        }.getOrNull()
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private suspend fun requestWindowPixelCopy(window: android.view.Window, target: Bitmap): Int {
    val thread = HandlerThread("moxue-pixel-copy").apply { start() }
    val handler = Handler(thread.looper)
    return try {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { thread.quitSafely() } }
            try {
                PixelCopy.request(
                    window,
                    target,
                    { status ->
                        if (cont.isActive) cont.resume(status)
                    },
                    handler,
                )
            } catch (error: Throwable) {
                if (cont.isActive) cont.resume(-1)
            }
        }
    } finally {
        runCatching { thread.quitSafely() }
    }
}

/**
 * Returns true if the Android system clipboard currently advertises an image item.
 */
internal fun hasClipboardImage(context: Context): Boolean = runCatching {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
    if (!clipboard.hasPrimaryClip()) return@runCatching false
    val description = clipboard.primaryClipDescription
    if (description != null) {
        for (index in 0 until description.mimeTypeCount) {
            if (description.getMimeType(index).startsWith("image/", ignoreCase = true)) return@runCatching true
        }
    }
    val clip = clipboard.primaryClip ?: return@runCatching false
    for (index in 0 until clip.itemCount) {
        val uri = clip.getItemAt(index).uri ?: continue
        val mime = context.contentResolver.getType(uri)
        if (mime != null && mime.startsWith("image/", ignoreCase = true)) return@runCatching true
    }
    false
}.getOrDefault(false)

/**
 * Decodes the first image URI on the Android system clipboard (upright, bounded to [maxEdge]),
 * or returns null if the clipboard does not hold a readable image.
 */
internal suspend fun readClipboardImage(context: Context, maxEdge: Int = MAX_CLIPBOARD_EDGE): Bitmap? =
    withContext(Dispatchers.IO) {
        val uri = runCatching {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching null
            val clip = clipboard.primaryClip ?: return@runCatching null
            (0 until clip.itemCount).firstNotNullOfOrNull { idx -> clip.getItemAt(idx).uri }
        }.getOrNull() ?: return@withContext null
        decodeClipboardUri(context, uri, maxEdge)
    }

private fun decodeClipboardUri(context: Context, uri: Uri, maxEdge: Int): Bitmap? = runCatching {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) {
        sample *= 2
    }
    val decoded = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(
            it,
            null,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    } ?: return null

    // Apply EXIF rotation when the clipboard provider exposes seekable/stream EXIF metadata.
    val oriented = NotebookImageStore.upright(decoded) {
        val stream = requireNotNull(resolver.openInputStream(uri))
        stream.use { androidx.exifinterface.media.ExifInterface(it) }
    }
    oriented
}.getOrNull()

/**
 * Writes [bitmap] as a full-resolution PNG inside `filesDir/media/captures/` and warms
 * [NotebookImageStore] so the newly pasted [InkImage] renders immediately on the next frame.
 */
internal suspend fun saveBitmapToCaptureMedia(bitmap: Bitmap, filesDir: File): SavedScreenCapture =
    withContext(Dispatchers.IO) {
        val dir = File(filesDir, CAPTURE_MEDIA_SUBDIR).apply { mkdirs() }
        val file = File(dir, "cap-${UUID.randomUUID()}.png")
        try {
            file.outputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    "Failed to encode screenshot PNG"
                }
            }
            // Warm the shared decoded cache so InkCanvasView draws on the very first frame.
            NotebookImageStore.get(file.absolutePath, filesDir, allowDecode = true)
            SavedScreenCapture(
                absolutePath = file.absolutePath,
                widthPx = bitmap.width,
                heightPx = bitmap.height,
            )
        } catch (error: Throwable) {
            runCatching { file.delete() }
            throw error
        }
    }

/**
 * Crops [source] at full native pixel resolution using normalized coordinates [normRect] (`0f..1f`),
 * writes the PNG into `filesDir/media/captures/`, and returns a [SavedScreenCapture].
 */
internal suspend fun cropAndSaveScreenCapture(
    source: Bitmap,
    normRect: Rect,
    filesDir: File,
): SavedScreenCapture = withContext(Dispatchers.IO) {
    val srcW = source.width
    val srcH = source.height
    require(srcW > 0 && srcH > 0) { "Source capture bitmap is empty" }
    val pxLeft = (normRect.left.coerceIn(0f, 1f) * srcW).roundToInt().coerceIn(0, srcW - 1)
    val pxTop = (normRect.top.coerceIn(0f, 1f) * srcH).roundToInt().coerceIn(0, srcH - 1)
    val pxRight = (normRect.right.coerceIn(0f, 1f) * srcW).roundToInt().coerceIn(pxLeft + 1, srcW)
    val pxBottom = (normRect.bottom.coerceIn(0f, 1f) * srcH).roundToInt().coerceIn(pxTop + 1, srcH)
    val cropW = (pxRight - pxLeft).coerceAtLeast(1)
    val cropH = (pxBottom - pxTop).coerceAtLeast(1)
    val cropped = Bitmap.createBitmap(source, pxLeft, pxTop, cropW, cropH)
    try {
        saveBitmapToCaptureMedia(cropped, filesDir)
    } finally {
        if (cropped !== source) cropped.recycle()
    }
}

/**
 * Builds a standard movable, resizable, undoable, persistent [InkImage] from [saved], preserving
 * exact pixel aspect ratio and placing it cleanly at the visible center of [page] (never off-screen).
 */
internal fun buildPastedCaptureInkImage(
    saved: SavedScreenCapture,
    page: NotebookPage,
    layerId: String,
    canvas: InkCanvasView?,
    infiniteCanvas: Boolean,
    fallbackCenterX: Float = 0.5f,
    fallbackCenterY: Float = 0.5f,
): InkImage {
    val cropW = saved.widthPx.coerceAtLeast(1).toFloat()
    val cropH = saved.heightPx.coerceAtLeast(1).toFloat()
    val cropAspect = cropH / cropW
    val pageShape = (canvas?.pageShape ?: 1.6f).coerceIn(0.35f, 3.0f)
    // In InkCanvasView, displayed H/W = (image.height / image.width) * pageShape.
    val normRatio = (cropAspect / pageShape).coerceIn(0.05f, 20f)

    var visLeft = 0f
    var visTop = 0f
    var visRight = 1f
    var visBottom = 1f
    var centerX = fallbackCenterX
    var centerY = fallbackCenterY
    var naturalW: Float? = null

    if (canvas != null && canvas.width > 0 && canvas.height > 0) {
        val localRect = android.graphics.Rect()
        val hasVisible = canvas.getLocalVisibleRect(localRect) && localRect.width() > 0 && localRect.height() > 0
        val leftPx = if (hasVisible) localRect.left.toFloat() else 0f
        val topPx = if (hasVisible) localRect.top.toFloat() else 0f
        val rightPx = if (hasVisible) localRect.right.toFloat() else canvas.width.toFloat()
        val bottomPx = if (hasVisible) localRect.bottom.toFloat() else canvas.height.toFloat()

        val tl = canvas.pagePoint(leftPx, topPx)
        val br = canvas.pagePoint(rightPx, bottomPx)
        if (infiniteCanvas) {
            visLeft = min(tl.x, br.x)
            visRight = max(tl.x, br.x)
            visTop = min(tl.y, br.y)
            visBottom = max(tl.y, br.y)
        } else {
            visLeft = min(tl.x, br.x).coerceIn(0f, 1f)
            visRight = max(tl.x, br.x).coerceIn(0f, 1f)
            visTop = min(tl.y, br.y).coerceIn(0f, 1f)
            visBottom = max(tl.y, br.y).coerceIn(0f, 1f)
        }
        if (visRight - visLeft > 0.04f && visBottom - visTop > 0.04f) {
            centerX = (visLeft + visRight) / 2f
            centerY = (visTop + visBottom) / 2f
        }
        val pageWidthPx = canvas.width * canvas.zoom.coerceAtLeast(0.05f)
        if (pageWidthPx > 1f) {
            naturalW = cropW / pageWidthPx
        }
    }

    val visW = (visRight - visLeft).coerceAtLeast(0.12f)
    val visH = (visBottom - visTop).coerceAtLeast(0.12f)
    val maxW = if (infiniteCanvas) visW * 0.64f else min(visW * 0.64f, 0.86f)
    val maxH = if (infiniteCanvas) visH * 0.64f else min(visH * 0.64f, 0.86f)
    val minW = min(maxW, visW * 0.24f)

    var width = (naturalW ?: (visW * 0.50f)).coerceIn(minW, maxW)
    var height = width * normRatio
    if (height > maxH) {
        height = maxH
        width = height / normRatio
    }
    if (width > maxW) {
        width = maxW
        height = width * normRatio
    }
    width = width.coerceAtLeast(0.03f)
    height = height.coerceAtLeast(0.02f)

    var x = centerX - width / 2f
    var y = centerY - height / 2f
    if (!infiniteCanvas) {
        val marginX = min(0.02f, ((1f - width) / 2f).coerceAtLeast(0f))
        val marginY = min(0.02f, ((1f - height) / 2f).coerceAtLeast(0f))
        x = x.coerceIn(marginX, (1f - width - marginX).coerceAtLeast(0f))
        y = y.coerceIn(marginY, (1f - height - marginY).coerceAtLeast(0f))
    }

    val z = PageOrder.objects(page, layerId)
        .map { PageOrder.z(it) }
        .filter { it < PageOrder.INK }
        .maxOrNull()
        ?.let { (it + PageOrder.INK) / 2f } ?: 0f

    return InkImage(
        path = saved.absolutePath,
        x = x,
        y = y,
        width = width,
        height = height,
        layerId = layerId,
        z = z,
    )
}

/**
 * State & action controller for Moxue's full-screen arbitrary-rectangle capture tool.
 *
 * Create via [rememberScreenRectCaptureController] inside `NotebookEditor`, trigger
 * [startInAppCapture] from the toolbar/pen bar, and render [ScreenRectCaptureOverlay] at the
 * top of the editor's root `Box`.
 */
internal class ScreenRectCaptureController internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val launchProjectionIntent: (Intent) -> Unit,
) {
    /** True while the full-screen arbitrary-rectangle selector overlay is visible. */
    var isActive: Boolean by mutableStateOf(false)
        private set

    /** True while waiting for cross-app MediaProjection or saving the cropped PNG. */
    var isBusy: Boolean by mutableStateOf(false)
        private set

    /** True while an in-app PixelCopy request is running (kept silent so no spinner enters the capture). */
    private var capturingInApp: Boolean = false

    /** Current full-screen bitmap being cropped. */
    var capturedBitmap: Bitmap? by mutableStateOf(null)
        private set

    /** Origin of [capturedBitmap]. */
    var captureSource: ScreenCaptureSource by mutableStateOf(ScreenCaptureSource.InAppWindow)
        private set

    /** Current arbitrary-rectangle selection in normalized bitmap coordinates (`0f..1f`), or null before drawing. */
    var selection: Rect? by mutableStateOf(null)
        internal set

    /** Whether the Android system clipboard currently contains an image. */
    var clipboardAvailable: Boolean by mutableStateOf(false)
        private set

    /**
     * Primary instant capture path (zero system dialog): captures the current Activity window
     * via `PixelCopy` and immediately opens the full-screen arbitrary-rectangle selector.
     */
    fun startInAppCapture() {
        if (capturingInApp || isBusy) return
        val activity = context.resolveCaptureActivity()
        if (activity == null) {
            Toast.makeText(context, "当前窗口不支持截屏", Toast.LENGTH_SHORT).show()
            return
        }
        capturingInApp = true
        scope.launch {
            try {
                val bitmap = captureActivityWindow(activity)
                if (bitmap == null) {
                    Toast.makeText(context, "未能获取当前屏幕画面", Toast.LENGTH_SHORT).show()
                } else {
                    capturedBitmap = bitmap
                    captureSource = ScreenCaptureSource.InAppWindow
                    selection = null
                    clipboardAvailable = hasClipboardImage(context)
                    isActive = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(CAPTURE_TAG, "In-app capture failed", error)
                Toast.makeText(context, "截屏失败，请重试", Toast.LENGTH_SHORT).show()
            } finally {
                capturingInApp = false
            }
        }
    }

    /**
     * Cross-app full-screen capture path: requests system MediaProjection permission and grabs
     * a full-device frame into the exact same arbitrary-rectangle selector.
     */
    fun startCrossAppCapture() {
        if (isBusy) return
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            Toast.makeText(context, "此设备不支持跨应用截屏", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            launchProjectionIntent(manager.createScreenCaptureIntent())
        } catch (error: Throwable) {
            Log.w(CAPTURE_TAG, "Failed launching MediaProjection intent", error)
            Toast.makeText(context, "无法启动系统截屏授权", Toast.LENGTH_SHORT).show()
        }
    }

    /** Called internally by [rememberScreenRectCaptureController] when the OS consent dialog finishes. */
    internal fun onProjectionConsentResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            Toast.makeText(context, "已取消跨应用截屏", Toast.LENGTH_SHORT).show()
            return
        }
        isBusy = true
        ScreenProjectionService.requestCapture(context, resultCode, data) { result ->
            isBusy = false
            result.onSuccess { bitmap ->
                capturedBitmap = bitmap
                captureSource = ScreenCaptureSource.CrossAppProjection
                selection = null
                clipboardAvailable = hasClipboardImage(context)
                isActive = true
            }.onFailure { error ->
                Log.w(CAPTURE_TAG, "Cross-app MediaProjection capture failed", error)
                Toast.makeText(context, "跨应用截屏失败，请确认系统授权后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Loads an image from the Android system clipboard into the crop selector (pre-selected full
     * frame so the user can crop or immediately tap "贴到笔记").
     */
    fun startClipboardCapture() {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                val bitmap = readClipboardImage(context)
                if (bitmap == null) {
                    clipboardAvailable = false
                    Toast.makeText(context, "剪贴板暂无可用图片", Toast.LENGTH_SHORT).show()
                } else {
                    capturedBitmap = bitmap
                    captureSource = ScreenCaptureSource.Clipboard
                    selection = Rect(0f, 0f, 1f, 1f)
                    clipboardAvailable = true
                    isActive = true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(CAPTURE_TAG, "Reading clipboard image failed", error)
                Toast.makeText(context, "读取剪贴板图片失败", Toast.LENGTH_SHORT).show()
            } finally {
                isBusy = false
            }
        }
    }

    /**
     * One-tap helper: reads an image directly from the Android system clipboard, writes it into
     * notebook attachment storage, and passes it to [onPasteToNote] without opening the crop UI.
     */
    fun pasteFromClipboardDirectly(onPasteToNote: (SavedScreenCapture) -> Boolean) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                val bitmap = readClipboardImage(context)
                if (bitmap == null) {
                    Toast.makeText(context, "剪贴板暂无可用图片", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val saved = try {
                    saveBitmapToCaptureMedia(bitmap, context.filesDir)
                } finally {
                    bitmap.recycle()
                }
                val inserted = onPasteToNote(saved)
                if (inserted) {
                    Toast.makeText(context, "已粘贴剪贴板图片", Toast.LENGTH_SHORT).show()
                } else {
                    withContext(Dispatchers.IO) { runCatching { File(saved.absolutePath).delete() } }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(CAPTURE_TAG, "Direct clipboard paste failed", error)
                Toast.makeText(context, "粘贴剪贴板图片失败", Toast.LENGTH_SHORT).show()
            } finally {
                isBusy = false
            }
        }
    }

    /** Clears the current rectangle so the user can drag a new one. */
    fun resetSelection() {
        selection = null
    }

    /** Dismisses the capture overlay without inserting anything. */
    fun cancel() {
        isActive = false
        isBusy = false
        selection = null
        capturedBitmap = null
    }

    /** Crops the current [selection] at full pixel resolution, writes PNG, and invokes [onPasteToNote]. */
    internal fun confirmSelection(onPasteToNote: (SavedScreenCapture) -> Boolean) {
        val source = capturedBitmap ?: return
        val normRect = selection ?: return
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                val saved = cropAndSaveScreenCapture(source, normRect, context.filesDir)
                val inserted = onPasteToNote(saved)
                if (inserted) {
                    cancel()
                    Toast.makeText(context, "已贴到笔记", Toast.LENGTH_SHORT).show()
                } else {
                    withContext(Dispatchers.IO) { runCatching { File(saved.absolutePath).delete() } }
                    isBusy = false
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(CAPTURE_TAG, "Failed saving cropped screen capture", error)
                Toast.makeText(context, "保存截屏失败，请重试", Toast.LENGTH_SHORT).show()
                isBusy = false
            }
        }
    }
}

/**
 * Remembers a [ScreenRectCaptureController] with the Android `MediaProjection` activity-result
 * contract wired automatically.
 */
@Composable
internal fun rememberScreenRectCaptureController(): ScreenRectCaptureController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controllerHolder = remember { arrayOfNulls<ScreenRectCaptureController>(1) }
    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        controllerHolder[0]?.onProjectionConsentResult(result.resultCode, result.data)
    }
    val latestLaunch by rememberUpdatedState<(Intent) -> Unit> { intent ->
        projectionLauncher.launch(intent)
    }
    val controller = remember(context, scope) {
        ScreenRectCaptureController(
            context = context,
            scope = scope,
            launchProjectionIntent = { latestLaunch(it) },
        )
    }
    controllerHolder[0] = controller
    return controller
}

/**
 * Full-screen arbitrary-rectangle capture overlay.
 *
 * Place as the last child of `NotebookEditor`'s root `Box`. When [controller.isActive] is false
 * (and not waiting on a cross-app projection), renders nothing.
 *
 * [onPasteToNote] receives the saved full-resolution PNG ([SavedScreenCapture]) on the main thread
 * and returns `true` when the [InkImage] was inserted onto the active page (closing the overlay),
 * or `false` if insertion was blocked (e.g. locked layer).
 */
@Composable
internal fun ScreenRectCaptureOverlay(
    controller: ScreenRectCaptureController,
    onPasteToNote: (SavedScreenCapture) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val bitmap = controller.capturedBitmap
    if (!controller.isActive) {
        if (controller.isBusy) {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .zIndex(100f)
                    .background(FolioColors.Scrim.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = FolioColors.Surface,
                    shadowElevation = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.4.dp,
                            color = FolioColors.Sage,
                        )
                        Text(
                            text = "正在获取屏幕画面…",
                            color = FolioColors.Ink,
                            fontSize = 14.sp,
                        )
                    }
                }
            }
        }
        return
    }
    if (bitmap == null) return

    BackHandler(enabled = true) { controller.cancel() }

    val latestPaste by rememberUpdatedState(onPasteToNote)
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val cornerHitRadiusPx = with(density) { 28.dp.toPx() }
    val edgeHitThicknessPx = with(density) { 22.dp.toPx() }
    val cornerArmPx = with(density) { 18.dp.toPx() }
    val edgeBarLenPx = with(density) { 26.dp.toPx() }
    val edgeBarThickPx = with(density) { 4.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .zIndex(100f)
            .background(FolioColors.Stage)
            .testTag(ScreenRectCaptureTags.OVERLAY),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val boxW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val boxH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val bmpW = bitmap.width.toFloat().coerceAtLeast(1f)
            val bmpH = bitmap.height.toFloat().coerceAtLeast(1f)
            val scale = min(boxW / bmpW, boxH / bmpH)
            val drawW = bmpW * scale
            val drawH = bmpH * scale
            val drawLeft = (boxW - drawW) / 2f
            val drawTop = (boxH - drawH) / 2f
            val imageRect = Rect(drawLeft, drawTop, drawLeft + drawW, drawTop + drawH)

            fun toScreenRect(norm: Rect): Rect = Rect(
                left = imageRect.left + norm.left * drawW,
                top = imageRect.top + norm.top * drawH,
                right = imageRect.left + norm.right * drawW,
                bottom = imageRect.top + norm.bottom * drawH,
            )

            fun toNormRect(screen: Rect): Rect = Rect(
                left = ((screen.left - imageRect.left) / drawW).coerceIn(0f, 1f),
                top = ((screen.top - imageRect.top) / drawH).coerceIn(0f, 1f),
                right = ((screen.right - imageRect.left) / drawW).coerceIn(0f, 1f),
                bottom = ((screen.bottom - imageRect.top) / drawH).coerceIn(0f, 1f),
            )

            fun clampPoint(offset: Offset): Offset = Offset(
                x = offset.x.coerceIn(imageRect.left, imageRect.right),
                y = offset.y.coerceIn(imageRect.top, imageRect.bottom),
            )

            // 1. Frozen full-screen image at native aspect ratio.
            ComposeImage(
                bitmap = imageBitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )

            // 2. Interactive dimmed scrim + arbitrary rectangle + 4-corner & 4-edge handles.
            val currentSelection = controller.selection
            val screenSel = currentSelection?.let(::toScreenRect)
            val minScreenSpan = MIN_SELECTION_PX.coerceAtMost(min(drawW, drawH) * 0.25f)

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ScreenRectCaptureTags.CANVAS)
                    .pointerInput(bitmap, imageRect) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (controller.isBusy) return@awaitEachGesture
                            down.consume()

                            val startPos = clampPoint(down.position)
                            val existingNorm = controller.selection
                            val existingScreen = existingNorm?.let(::toScreenRect)
                            val handle = if (existingScreen == null) {
                                CropDragHandle.NewRect
                            } else {
                                hitTestCropHandle(
                                    point = startPos,
                                    rect = existingScreen,
                                    cornerRadius = cornerHitRadiusPx,
                                    edgeThickness = edgeHitThicknessPx,
                                )
                            }

                            var activeScreenRect = when (handle) {
                                CropDragHandle.NewRect -> Rect(startPos.x, startPos.y, startPos.x, startPos.y)
                                else -> existingScreen ?: Rect(startPos.x, startPos.y, startPos.x, startPos.y)
                            }
                            var lastPos = startPos
                            var moved = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val current = clampPoint(change.position)
                                if (current != lastPos) {
                                    moved = true
                                    change.consume()
                                    activeScreenRect = when (handle) {
                                        CropDragHandle.NewRect -> Rect(
                                            left = min(startPos.x, current.x),
                                            top = min(startPos.y, current.y),
                                            right = max(startPos.x, current.x),
                                            bottom = max(startPos.y, current.y),
                                        )
                                        CropDragHandle.Move -> {
                                            val dx = current.x - lastPos.x
                                            val dy = current.y - lastPos.y
                                            val w = activeScreenRect.width
                                            val h = activeScreenRect.height
                                            val newLeft = (activeScreenRect.left + dx)
                                                .coerceIn(imageRect.left, (imageRect.right - w).coerceAtLeast(imageRect.left))
                                            val newTop = (activeScreenRect.top + dy)
                                                .coerceIn(imageRect.top, (imageRect.bottom - h).coerceAtLeast(imageRect.top))
                                            Rect(newLeft, newTop, newLeft + w, newTop + h)
                                        }
                                        CropDragHandle.TopLeft -> Rect(
                                            left = current.x.coerceIn(imageRect.left, activeScreenRect.right - minScreenSpan),
                                            top = current.y.coerceIn(imageRect.top, activeScreenRect.bottom - minScreenSpan),
                                            right = activeScreenRect.right,
                                            bottom = activeScreenRect.bottom,
                                        )
                                        CropDragHandle.TopRight -> Rect(
                                            left = activeScreenRect.left,
                                            top = current.y.coerceIn(imageRect.top, activeScreenRect.bottom - minScreenSpan),
                                            right = current.x.coerceIn(activeScreenRect.left + minScreenSpan, imageRect.right),
                                            bottom = activeScreenRect.bottom,
                                        )
                                        CropDragHandle.BottomLeft -> Rect(
                                            left = current.x.coerceIn(imageRect.left, activeScreenRect.right - minScreenSpan),
                                            top = activeScreenRect.top,
                                            right = activeScreenRect.right,
                                            bottom = current.y.coerceIn(activeScreenRect.top + minScreenSpan, imageRect.bottom),
                                        )
                                        CropDragHandle.BottomRight -> Rect(
                                            left = activeScreenRect.left,
                                            top = activeScreenRect.top,
                                            right = current.x.coerceIn(activeScreenRect.left + minScreenSpan, imageRect.right),
                                            bottom = current.y.coerceIn(activeScreenRect.top + minScreenSpan, imageRect.bottom),
                                        )
                                        CropDragHandle.Top -> Rect(
                                            left = activeScreenRect.left,
                                            top = current.y.coerceIn(imageRect.top, activeScreenRect.bottom - minScreenSpan),
                                            right = activeScreenRect.right,
                                            bottom = activeScreenRect.bottom,
                                        )
                                        CropDragHandle.Bottom -> Rect(
                                            left = activeScreenRect.left,
                                            top = activeScreenRect.top,
                                            right = activeScreenRect.right,
                                            bottom = current.y.coerceIn(activeScreenRect.top + minScreenSpan, imageRect.bottom),
                                        )
                                        CropDragHandle.Left -> Rect(
                                            left = current.x.coerceIn(imageRect.left, activeScreenRect.right - minScreenSpan),
                                            top = activeScreenRect.top,
                                            right = activeScreenRect.right,
                                            bottom = activeScreenRect.bottom,
                                        )
                                        CropDragHandle.Right -> Rect(
                                            left = activeScreenRect.left,
                                            top = activeScreenRect.top,
                                            right = current.x.coerceIn(activeScreenRect.left + minScreenSpan, imageRect.right),
                                            bottom = activeScreenRect.bottom,
                                        )
                                    }
                                    lastPos = current
                                    if (activeScreenRect.width >= 2f && activeScreenRect.height >= 2f) {
                                        controller.selection = toNormRect(activeScreenRect)
                                    }
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                            }

                            // Discard accidental tiny taps when drawing a new rectangle.
                            if (handle == CropDragHandle.NewRect) {
                                if (!moved || activeScreenRect.width < minScreenSpan || activeScreenRect.height < minScreenSpan) {
                                    controller.selection = null
                                } else {
                                    controller.selection = toNormRect(activeScreenRect)
                                }
                            }
                        }
                    },
            ) {
                val sel = screenSel
                if (sel == null) {
                    drawRect(FolioColors.Scrim.copy(alpha = 0.42f))
                } else {
                    // Dim everything outside the arbitrary selection rectangle.
                    val cutout = Path().apply { addRect(sel) }
                    clipPath(cutout, ClipOp.Difference) {
                        drawRect(FolioColors.Scrim.copy(alpha = 0.56f))
                    }

                    // Crisp double-contrast outline (visible on both white paper and dark screens).
                    drawRect(
                        color = FolioColors.Scrim.copy(alpha = 0.40f),
                        topLeft = sel.topLeft,
                        size = sel.size,
                        style = Stroke(width = 3.2.dp.toPx()),
                    )
                    drawRect(
                        color = FolioColors.OnStage,
                        topLeft = sel.topLeft,
                        size = sel.size,
                        style = Stroke(width = 1.75.dp.toPx()),
                    )

                    // Subtle rule-of-thirds composition guides inside the rectangle.
                    if (sel.width > 48.dp.toPx() && sel.height > 48.dp.toPx()) {
                        val guideColor = FolioColors.OnStage.copy(alpha = 0.25f)
                        val guideWidth = 0.8.dp.toPx()
                        for (i in 1..2) {
                            val gx = sel.left + sel.width * i / 3f
                            val gy = sel.top + sel.height * i / 3f
                            drawLine(guideColor, Offset(gx, sel.top), Offset(gx, sel.bottom), guideWidth)
                            drawLine(guideColor, Offset(sel.left, gy), Offset(sel.right, gy), guideWidth)
                        }
                    }

                    // 4-corner precision L-bracket handles.
                    val arm = min(cornerArmPx, min(sel.width, sel.height) * 0.35f)
                    val bracketStroke = 3.5.dp.toPx()
                    val bracketColor = FolioColors.OnStage
                    val accentColor = FolioColors.Sage

                    fun drawCorner(cx: Float, cy: Float, dx: Float, dy: Float) {
                        drawLine(bracketColor, Offset(cx, cy), Offset(cx + dx * arm, cy), bracketStroke, cap = StrokeCap.Round)
                        drawLine(bracketColor, Offset(cx, cy), Offset(cx, cy + dy * arm), bracketStroke, cap = StrokeCap.Round)
                        drawCircle(accentColor, radius = 4.2.dp.toPx(), center = Offset(cx, cy))
                        drawCircle(bracketColor, radius = 4.2.dp.toPx(), center = Offset(cx, cy), style = Stroke(1.4.dp.toPx()))
                    }

                    drawCorner(sel.left, sel.top, 1f, 1f)
                    drawCorner(sel.right, sel.top, -1f, 1f)
                    drawCorner(sel.left, sel.bottom, 1f, -1f)
                    drawCorner(sel.right, sel.bottom, -1f, -1f)

                    // 4-edge midpoint drag pills.
                    val hPillLen = min(edgeBarLenPx, (sel.width - arm * 2.2f).coerceAtLeast(0f))
                    val vPillLen = min(edgeBarLenPx, (sel.height - arm * 2.2f).coerceAtLeast(0f))
                    val pillRadius = CornerRadius(edgeBarThickPx / 2f, edgeBarThickPx / 2f)

                    if (hPillLen > 8.dp.toPx()) {
                        val midX = (sel.left + sel.right) / 2f
                        for (ey in listOf(sel.top, sel.bottom)) {
                            val topLeft = Offset(midX - hPillLen / 2f, ey - edgeBarThickPx / 2f)
                            val sz = Size(hPillLen, edgeBarThickPx)
                            drawRoundRect(FolioColors.Scrim.copy(alpha = 0.45f), topLeft, sz, pillRadius, style = Stroke(2.dp.toPx()))
                            drawRoundRect(FolioColors.OnStage, topLeft, sz, pillRadius)
                        }
                    }
                    if (vPillLen > 8.dp.toPx()) {
                        val midY = (sel.top + sel.bottom) / 2f
                        for (ex in listOf(sel.left, sel.right)) {
                            val topLeft = Offset(ex - edgeBarThickPx / 2f, midY - vPillLen / 2f)
                            val sz = Size(edgeBarThickPx, vPillLen)
                            drawRoundRect(FolioColors.Scrim.copy(alpha = 0.45f), topLeft, sz, pillRadius, style = Stroke(2.dp.toPx()))
                            drawRoundRect(FolioColors.OnStage, topLeft, sz, pillRadius)
                        }
                    }
                }
            }

            // 3. Live pixel dimension badge floating cleanly near the selection rectangle.
            if (currentSelection != null && screenSel != null) {
                val cropW = (currentSelection.width * bitmap.width).roundToInt().coerceAtLeast(1)
                val cropH = (currentSelection.height * bitmap.height).roundToInt().coerceAtLeast(1)
                val badgeMargin = with(density) { 8.dp.toPx() }
                val badgeHeightEst = with(density) { 26.dp.toPx() }
                val badgeX = screenSel.left.coerceIn(badgeMargin, (boxW - with(density) { 120.dp.toPx() }).coerceAtLeast(badgeMargin))
                val badgeY = if (screenSel.top - badgeHeightEst - badgeMargin > with(density) { 56.dp.toPx() }) {
                    screenSel.top - badgeHeightEst - badgeMargin
                } else {
                    (screenSel.top + badgeMargin).coerceAtMost(boxH - badgeHeightEst - badgeMargin)
                }
                Surface(
                    modifier = Modifier.offset { IntOffset(badgeX.roundToInt(), badgeY.roundToInt()) },
                    shape = RoundedCornerShape(10.dp),
                    color = FolioColors.Stage.copy(alpha = 0.78f),
                ) {
                    Text(
                        text = "$cropW × $cropH",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        color = FolioColors.OnStage,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // 4. Compact top instruction pill.
            val hintText = when {
                currentSelection != null -> "拖动四角或四边微调 · 拖动框内移动"
                controller.captureSource == ScreenCaptureSource.CrossAppProjection -> "跨应用截屏 · 拖动框选任意区域"
                controller.captureSource == ScreenCaptureSource.Clipboard -> "剪贴板图片 · 拖动框选任意区域"
                else -> "截屏 · 拖动框选任意区域"
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 10.dp),
                shape = RoundedCornerShape(20.dp),
                color = FolioColors.Stage.copy(alpha = 0.76f),
            ) {
                Text(
                    text = hintText,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    color = FolioColors.OnStage,
                    fontSize = 12.sp,
                )
            }

            // 5. Floating bottom action toolbar.
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 14.dp, vertical = 14.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {},
                shape = RoundedCornerShape(26.dp),
                color = FolioColors.Surface,
                border = BorderStroke(1.dp, FolioColors.ChromeLine),
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { controller.cancel() },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(ScreenRectCaptureTags.CANCEL),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(Lucide.X, contentDescription = null, modifier = Modifier.size(16.dp), tint = FolioColors.Ink)
                        Spacer(Modifier.width(4.dp))
                        Text("取消", color = FolioColors.Ink, fontSize = 13.sp)
                    }

                    TextButton(
                        onClick = { controller.resetSelection() },
                        enabled = currentSelection != null && !controller.isBusy,
                        modifier = Modifier.testTag(ScreenRectCaptureTags.RESET),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = "重选",
                            color = if (currentSelection != null && !controller.isBusy) FolioColors.Ink else FolioColors.Disabled,
                            fontSize = 13.sp,
                        )
                    }

                    TextButton(
                        onClick = { controller.startCrossAppCapture() },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(ScreenRectCaptureTags.CROSS_APP),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(Lucide.Monitor, contentDescription = null, modifier = Modifier.size(16.dp), tint = FolioColors.SageText)
                        Spacer(Modifier.width(4.dp))
                        Text("跨应用截屏", color = FolioColors.SageText, fontSize = 13.sp)
                    }

                    if (controller.clipboardAvailable) {
                        TextButton(
                            onClick = { controller.startClipboardCapture() },
                            enabled = !controller.isBusy,
                            modifier = Modifier.testTag(ScreenRectCaptureTags.CLIPBOARD),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Lucide.Image, contentDescription = null, modifier = Modifier.size(16.dp), tint = FolioColors.Ink)
                            Spacer(Modifier.width(4.dp))
                            Text("剪贴板", color = FolioColors.Ink, fontSize = 13.sp)
                        }
                    }

                    Button(
                        onClick = { controller.confirmSelection(latestPaste) },
                        enabled = currentSelection != null && !controller.isBusy,
                        modifier = Modifier.testTag(ScreenRectCaptureTags.CONFIRM),
                        shape = RoundedCornerShape(20.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = FolioColors.SageStrong,
                            contentColor = FolioColors.OnAccent,
                            disabledContainerColor = FolioColors.SurfaceRaised,
                            disabledContentColor = FolioColors.Disabled,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        if (controller.isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(15.dp),
                                strokeWidth = 2.dp,
                                color = FolioColors.OnAccent,
                            )
                        } else {
                            Icon(Lucide.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text("贴到笔记", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
}

/**
 * Hit-tests 4 corners, then 4 edges, then interior move, else starts a new rectangle.
 */
private fun hitTestCropHandle(
    point: Offset,
    rect: Rect,
    cornerRadius: Float,
    edgeThickness: Float,
): CropDragHandle {
    // Shrink hit radii slightly when the selection itself is compact so corners don't swallow the interior.
    val effCornerR = min(cornerRadius, max(14f, min(rect.width, rect.height) * 0.38f))
    val effEdgeT = min(edgeThickness, max(12f, min(rect.width, rect.height) * 0.28f))

    val corners = listOf(
        CropDragHandle.TopLeft to Offset(rect.left, rect.top),
        CropDragHandle.TopRight to Offset(rect.right, rect.top),
        CropDragHandle.BottomLeft to Offset(rect.left, rect.bottom),
        CropDragHandle.BottomRight to Offset(rect.right, rect.bottom),
    )
    var bestCorner: CropDragHandle? = null
    var bestCornerDist = effCornerR
    for ((handle, corner) in corners) {
        val dist = hypot(point.x - corner.x, point.y - corner.y)
        if (dist <= bestCornerDist) {
            bestCornerDist = dist
            bestCorner = handle
        }
    }
    if (bestCorner != null) return bestCorner

    val withinX = point.x in (rect.left - effEdgeT)..(rect.right + effEdgeT)
    val withinY = point.y in (rect.top - effEdgeT)..(rect.bottom + effEdgeT)
    val nearTop = withinX && abs(point.y - rect.top) <= effEdgeT
    val nearBottom = withinX && abs(point.y - rect.bottom) <= effEdgeT
    val nearLeft = withinY && abs(point.x - rect.left) <= effEdgeT
    val nearRight = withinY && abs(point.x - rect.right) <= effEdgeT

    if (nearTop || nearBottom || nearLeft || nearRight) {
        val candidates = buildList {
            if (nearTop) add(CropDragHandle.Top to abs(point.y - rect.top))
            if (nearBottom) add(CropDragHandle.Bottom to abs(point.y - rect.bottom))
            if (nearLeft) add(CropDragHandle.Left to abs(point.x - rect.left))
            if (nearRight) add(CropDragHandle.Right to abs(point.x - rect.right))
        }
        return candidates.minBy { it.second }.first
    }

    return if (rect.contains(point)) CropDragHandle.Move else CropDragHandle.NewRect
}
