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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import com.composables.icons.lucide.Lucide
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val CAPTURE_TAG = "ScreenRectCapture"
private const val CAPTURE_MEDIA_SUBDIR = "media/captures"
private const val MAX_CLIPBOARD_EDGE = 2560

/** Minimum drag box edge (in dp) required to paste on release — prevents accidental tiny taps. */
internal const val MIN_CAPTURE_SELECTION_DP = 16f

/** Pure guard: returns true only when the dragged box is large enough on both axes to paste. */
internal fun isValidCaptureSelection(widthPx: Float, heightPx: Float, minEdgePx: Float): Boolean =
    widthPx.isFinite() && heightPx.isFinite() && minEdgePx.isFinite() &&
        widthPx >= minEdgePx && heightPx >= minEdgePx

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

private tailrec fun Context.resolveCaptureActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.resolveCaptureActivity()
    else -> null
}

/**
 * Instant in-app fallback capture (zero system dialog): captures the full [Activity.window] via
 * [PixelCopy] on Android 8.0+, with a software `decorView.draw` fallback.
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
            } catch (_: Throwable) {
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

    NotebookImageStore.upright(decoded) {
        val stream = requireNotNull(resolver.openInputStream(uri))
        stream.use { androidx.exifinterface.media.ExifInterface(it) }
    }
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
 * exact pixel aspect ratio and placing it cleanly at the visible center of [page] at a moderate size.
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
    val viewport = resolveVisiblePaperViewport(
        canvas = canvas,
        infiniteCanvas = infiniteCanvas,
        fallbackCenterX = fallbackCenterX,
        fallbackCenterY = fallbackCenterY,
    )
    val placed = computeCenteredImageRect(
        pixelSize = ImagePixelSize(saved.widthPx, saved.heightPx),
        viewport = viewport,
    )
    val z = PageOrder.objects(page, layerId)
        .map { PageOrder.z(it) }
        .filter { it < PageOrder.INK }
        .maxOrNull()
        ?.let { (it + PageOrder.INK) / 2f } ?: 0f

    return InkImage(
        path = saved.absolutePath,
        x = placed.x,
        y = placed.y,
        width = placed.width,
        height = placed.height,
        layerId = layerId,
        z = z,
    )
}

/**
 * State & action controller for Moxue's direct full-screen cross-app capture flow.
 *
 * Tapping "截屏" invokes [startDefaultCapture]:
 * 1. If a live [ScreenProjectionService] session exists, grabs a fresh full-screen frame instantly
 *    with ZERO system prompts.
 * 2. Otherwise requests Android 14+ default-display ("整个屏幕") MediaProjection consent once for
 *    the session.
 * 3. If declined or unsupported, gracefully falls back to in-app window capture so the user is
 *    never blocked.
 * 4. In the frozen full-screen overlay, dragging any rectangle >= 16dp and releasing immediately
 *    crops and pastes straight into the active note pane.
 */
internal class ScreenRectCaptureController internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val launchProjectionIntent: (Intent) -> Unit,
) {
    /** True while the frozen full-screen drag-to-paste overlay is visible. */
    var isActive: Boolean by mutableStateOf(false)
        private set

    /** True while grabbing a cross-app frame or saving the cropped PNG. */
    var isBusy: Boolean by mutableStateOf(false)
        private set

    /** True while an in-app PixelCopy request is running (silent so no spinner enters the capture). */
    private var capturingInApp: Boolean = false

    /** Current full-screen bitmap being cropped. */
    var capturedBitmap: Bitmap? by mutableStateOf(null)
        private set

    /** Origin of [capturedBitmap]. */
    var captureSource: ScreenCaptureSource by mutableStateOf(ScreenCaptureSource.CrossAppProjection)
        private set

    /** Live drag rectangle in normalized bitmap coordinates (`0f..1f`), or null while idle. */
    var selection: Rect? by mutableStateOf(null)
        internal set

    /** Whether the Android system clipboard currently contains an image. */
    var clipboardAvailable: Boolean by mutableStateOf(false)
        private set

    /**
     * Primary toolbar entry point: defaults directly to full-screen cross-app capture.
     * Reuses any live projection session with zero dialogs, forces Android 14+ default display
     * ("整个屏幕") on first authorization, and gracefully falls back to in-app capture on denial.
     */
    fun startDefaultCapture() {
        if (capturingInApp || isBusy) return
        if (ScreenProjectionService.hasActiveSession()) {
            isBusy = true
            ScreenProjectionService.captureFromSession(context) { result ->
                isBusy = false
                result.onSuccess { bitmap ->
                    presentCapturedBitmap(bitmap, ScreenCaptureSource.CrossAppProjection)
                }.onFailure { error ->
                    Log.w(CAPTURE_TAG, "Reused projection capture failed, falling back to in-app", error)
                    startInAppCapture()
                }
            }
            return
        }
        startCrossAppCapture(fallbackToInAppOnUnavailable = true)
    }

    /**
     * Fallback instant capture path (zero system dialog): captures the current Activity window
     * via `PixelCopy` and immediately opens the drag-to-paste overlay.
     */
    fun startInAppCapture(notice: String? = null) {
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
                    if (!notice.isNullOrBlank()) {
                        Toast.makeText(context, notice, Toast.LENGTH_SHORT).show()
                    }
                    presentCapturedBitmap(bitmap, ScreenCaptureSource.InAppWindow)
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
     * Cross-app full-screen capture path: requests system MediaProjection permission with
     * Android 14+ default display config ("整个屏幕") and grabs a full-device frame.
     */
    fun startCrossAppCapture(fallbackToInAppOnUnavailable: Boolean = false) {
        if (isBusy) return
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (manager == null) {
            if (fallbackToInAppOnUnavailable) {
                startInAppCapture("此设备暂不支持跨应用截屏，已切换为当前页截屏")
            } else {
                Toast.makeText(context, "此设备不支持跨应用截屏", Toast.LENGTH_SHORT).show()
            }
            return
        }
        try {
            launchProjectionIntent(createDefaultDisplayProjectionIntent(manager))
        } catch (error: Throwable) {
            Log.w(CAPTURE_TAG, "Failed launching MediaProjection intent", error)
            if (fallbackToInAppOnUnavailable) {
                startInAppCapture("无法启动系统截屏授权，已切换为当前页截屏")
            } else {
                Toast.makeText(context, "无法启动系统截屏授权", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Called internally by [rememberScreenRectCaptureController] when the OS consent dialog finishes. */
    internal fun onProjectionConsentResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK || data == null) {
            // Gentle fallback: never block or strand the user when declining OS projection.
            startInAppCapture("已切换为当前页框选截屏")
            return
        }
        isBusy = true
        ScreenProjectionService.requestCapture(context, resultCode, data) { result ->
            isBusy = false
            result.onSuccess { bitmap ->
                presentCapturedBitmap(bitmap, ScreenCaptureSource.CrossAppProjection)
            }.onFailure { error ->
                Log.w(CAPTURE_TAG, "Cross-app MediaProjection capture failed, falling back to in-app", error)
                startInAppCapture("跨应用截屏未就绪，已切换为当前页截屏")
            }
        }
    }

    private fun presentCapturedBitmap(bitmap: Bitmap, source: ScreenCaptureSource) {
        capturedBitmap = bitmap
        captureSource = source
        selection = null
        clipboardAvailable = hasClipboardImage(context)
        isActive = true
    }

    /** Explicit one-shot delay. A return to this editor before the deadline cancels it. */
    fun captureOtherApp() {
        val activity = context.resolveCaptureActivity() ?: return
        if (isBusy || !ScreenProjectionService.hasActiveSession()) return
        cancel()
        isBusy = true
        Toast.makeText(context, "5 秒后截取整屏，请打开目标应用，随后返回墨学框选", Toast.LENGTH_LONG).show()
        if (!activity.moveTaskToBack(true)) { isBusy = false; return }
        scope.launch {
            kotlinx.coroutines.delay(5000)
            if (activity.hasWindowFocus() || !ScreenProjectionService.hasActiveSession()) {
                isBusy = false
                return@launch
            }
            ScreenProjectionService.captureFromSession(context) { result ->
                isBusy = false
                result.onSuccess { presentCapturedBitmap(it, ScreenCaptureSource.CrossAppProjection) }
                    .onFailure { Toast.makeText(context, "截屏未完成，请重新授权", Toast.LENGTH_SHORT).show() }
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

    /** Crops [normRect] at full pixel resolution, writes PNG, and pastes directly into the active note. */
    internal fun commitSelection(normRect: Rect, onPasteToNote: (SavedScreenCapture) -> Boolean) {
        val source = capturedBitmap ?: return
        if (isBusy) return
        selection = normRect
        isBusy = true
        scope.launch {
            try {
                val saved = cropAndSaveScreenCapture(source, normRect, context.filesDir)
                val inserted = onPasteToNote(saved)
                if (inserted) {
                    cancel()
                } else {
                    withContext(Dispatchers.IO) { runCatching { File(saved.absolutePath).delete() } }
                    selection = null
                    isBusy = false
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(CAPTURE_TAG, "Failed saving cropped screen capture", error)
                Toast.makeText(context, "保存截屏失败，请重试", Toast.LENGTH_SHORT).show()
                selection = null
                isBusy = false
            }
        }
    }

    /** Backwards-compatible alias that commits [selection]. */
    internal fun confirmSelection(onPasteToNote: (SavedScreenCapture) -> Boolean) {
        val normRect = selection ?: return
        commitSelection(normRect, onPasteToNote)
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
 * Minimalist one-drag-and-release full-screen capture overlay.
 *
 * Dragging any rectangle (>= 16dp) with finger or stylus and releasing immediately crops at native
 * resolution and pastes straight into the active note pane. Only a light top hint and "取消" button
 * (plus Back button) are shown — zero extra confirmation clicks.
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
            // Keep the projection source free of busy indicators.
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .zIndex(100f)
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
                contentAlignment = Alignment.Center,
            ) {
            }
        }
        return
    }
    if (bitmap == null) return

    BackHandler(enabled = true) { controller.cancel() }

    val latestPaste by rememberUpdatedState(onPasteToNote)
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    val minSelectionPx = with(density) { MIN_CAPTURE_SELECTION_DP.dp.toPx() }
    val cornerArmPx = with(density) { 16.dp.toPx() }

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

            // 2. One-drag direct box selection — release immediately pastes into the active note.
            val currentSelection = controller.selection
            val screenSel = currentSelection?.let(::toScreenRect)

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ScreenRectCaptureTags.CANVAS)
                    .pointerInput(bitmap, imageRect, minSelectionPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (controller.isBusy) return@awaitEachGesture
                            down.consume()

                            val startPos = clampPoint(down.position)
                            var activeScreenRect = Rect(startPos.x, startPos.y, startPos.x, startPos.y)
                            var moved = false

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val current = clampPoint(change.position)
                                if (current != startPos) {
                                    moved = true
                                    change.consume()
                                    activeScreenRect = Rect(
                                        left = min(startPos.x, current.x),
                                        top = min(startPos.y, current.y),
                                        right = max(startPos.x, current.x),
                                        bottom = max(startPos.y, current.y),
                                    )
                                    if (activeScreenRect.width >= 2f && activeScreenRect.height >= 2f) {
                                        controller.selection = toNormRect(activeScreenRect)
                                    }
                                }
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                            }

                            // Anti-misclick: ignore tiny drags (< 16dp) without exiting, so user can immediately redraw.
                            if (!moved || !isValidCaptureSelection(activeScreenRect.width, activeScreenRect.height, minSelectionPx)) {
                                controller.selection = null
                            } else {
                                controller.commitSelection(toNormRect(activeScreenRect), latestPaste)
                            }
                        }
                    },
            ) {
                val sel = screenSel
                if (sel == null) {
                    drawRect(FolioColors.Scrim.copy(alpha = 0.34f))
                } else {
                    val cutout = Path().apply { addRect(sel) }
                    clipPath(cutout, ClipOp.Difference) {
                        drawRect(FolioColors.Scrim.copy(alpha = 0.52f))
                    }
                    drawRect(
                        color = FolioColors.Scrim.copy(alpha = 0.38f),
                        topLeft = sel.topLeft,
                        size = sel.size,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                    drawRect(
                        color = FolioColors.OnStage,
                        topLeft = sel.topLeft,
                        size = sel.size,
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                    val arm = min(cornerArmPx, min(sel.width, sel.height) * 0.35f)
                    val strokeW = 3.dp.toPx()
                    fun drawCorner(cx: Float, cy: Float, dx: Float, dy: Float) {
                        drawLine(FolioColors.OnStage, Offset(cx, cy), Offset(cx + dx * arm, cy), strokeW, cap = StrokeCap.Round)
                        drawLine(FolioColors.OnStage, Offset(cx, cy), Offset(cx, cy + dy * arm), strokeW, cap = StrokeCap.Round)
                    }
                    drawCorner(sel.left, sel.top, 1f, 1f)
                    drawCorner(sel.right, sel.top, -1f, 1f)
                    drawCorner(sel.left, sel.bottom, 1f, -1f)
                    drawCorner(sel.right, sel.bottom, -1f, -1f)
                }
            }

            // 3. Live pixel dimension badge near the dragged rectangle.
            if (currentSelection != null && screenSel != null) {
                val cropW = (currentSelection.width * bitmap.width).roundToInt().coerceAtLeast(1)
                val cropH = (currentSelection.height * bitmap.height).roundToInt().coerceAtLeast(1)
                val badgeMargin = with(density) { 8.dp.toPx() }
                val badgeHeightEst = with(density) { 26.dp.toPx() }
                val badgeX = screenSel.left.coerceIn(badgeMargin, (boxW - with(density) { 116.dp.toPx() }).coerceAtLeast(badgeMargin))
                val badgeY = if (screenSel.top - badgeHeightEst - badgeMargin > with(density) { 52.dp.toPx() }) {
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

            // 4. Minimalist top hint + single lightweight cancel pill (zero bottom toolbar clutter).
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 10.dp, start = 14.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = FolioColors.Stage.copy(alpha = 0.74f),
                ) {
                    Text(
                        text = if (controller.isBusy) "正在贴入笔记…" else "拖动框选，松手直接贴入笔记",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = FolioColors.OnStage,
                        fontSize = 12.sp,
                    )
                }
                if (controller.captureSource == ScreenCaptureSource.CrossAppProjection) {
                    Surface(shape = RoundedCornerShape(20.dp), color = FolioColors.Surface) {
                        TextButton({ controller.captureOtherApp() }, enabled = !controller.isBusy) {
                            Text("截其他应用 · 5 秒", color = FolioColors.Ink, fontSize = 12.sp)
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = FolioColors.Surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, FolioColors.ChromeLine),
                    shadowElevation = 3.dp,
                ) {
                    TextButton(
                        onClick = { controller.cancel() },
                        enabled = !controller.isBusy,
                        modifier = Modifier.testTag(ScreenRectCaptureTags.CANCEL),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    ) {
                        Icon(Lucide.X, contentDescription = null, modifier = Modifier.size(15.dp), tint = FolioColors.Ink)
                        Spacer(Modifier.width(4.dp))
                        Text("取消", color = FolioColors.Ink, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
