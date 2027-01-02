package com.allient.folio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure policy helper: Android 14+ (API 34+) supports [MediaProjectionConfig.createConfigForDefaultDisplay]
 * so the OS consent sheet goes straight to full-display capture without the "Single app" dropdown
 * or the "Choose an app to share" second dialog.
 */
internal fun shouldUseDefaultDisplayProjectionConfig(sdkInt: Int): Boolean =
    sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

/**
 * Builds the system screen-capture consent [Intent], forcing default full display on Android 14+.
 */
internal fun createDefaultDisplayProjectionIntent(
    manager: MediaProjectionManager,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Intent = if (shouldUseDefaultDisplayProjectionConfig(sdkInt) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
    manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
} else {
    manager.createScreenCaptureIntent()
}

/**
 * Lightweight reusable foreground service for cross-app full-screen capture.
 *
 * After the first MediaProjection consent in a Moxue session, the projection stays ready in this
 * foreground service with its VirtualDisplay surface detached while idle (zero GPU/120Hz overhead),
 * and exposes a clear "停止快捷截屏" notification action. Subsequent taps on "截屏" reuse the live
 * projection with ZERO repeat OS prompts until the user stops it, the system revokes it via
 * [MediaProjection.Callback.onStop], or Moxue exits.
 */
class ScreenProjectionService : Service() {

    private data class StartRequest(
        val resultCode: Int,
        val resultData: Intent,
        val onResult: (Result<Bitmap>) -> Unit,
    )

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var currentWidth = 0
    private var currentHeight = 0
    private var currentDensity = 0

    private val frameCallback = AtomicReference<((Result<Bitmap>) -> Unit)?>(null)
    private val capturingFrame = AtomicBoolean(false)
    private var timeoutRunnable: Runnable? = null
    private var nudgeRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_SESSION) {
            terminateSession("已停止快捷截屏")
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_GRAB_REUSED) {
            val callback = pendingReuseCallback.getAndSet(null)
            if (callback == null) return START_NOT_STICKY
            if (mediaProjection == null || workerHandler == null) {
                dispatchOnMain(callback, Result.failure(IllegalStateException("屏幕采集会话已过期")))
                terminateSession("屏幕采集会话已过期")
                return START_NOT_STICKY
            }
            workerHandler?.post { grabFrameFromLiveSession(callback) }
            return START_NOT_STICKY
        }

        val request = pendingStartRequest.getAndSet(null)
        if (request == null) {
            if (mediaProjection == null) stopSelf(startId)
            return START_NOT_STICKY
        }

        // Promote to foreground BEFORE calling getMediaProjection (required on Android 10+ / 14+).
        try {
            ensureNotificationChannel()
            val notification = buildNotification()
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
        } catch (error: Throwable) {
            Log.w(TAG, "Failed to enter mediaProjection foreground state", error)
            dispatchOnMain(request.onResult, Result.failure(error))
            if (mediaProjection == null) stopSelf(startId)
            return START_NOT_STICKY
        }

        // Replace any older projection cleanly before opening the new session.
        releaseSessionResources("已被新的截屏会话替代")

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = try {
            projectionManager?.getMediaProjection(request.resultCode, request.resultData)
        } catch (error: Throwable) {
            Log.w(TAG, "getMediaProjection failed", error)
            dispatchOnMain(request.onResult, Result.failure(error))
            terminateSession("无法启动屏幕采集")
            return START_NOT_STICKY
        }
        if (projection == null) {
            dispatchOnMain(request.onResult, Result.failure(IllegalStateException("无法创建系统屏幕采集会话")))
            terminateSession("无法创建系统屏幕采集会话")
            return START_NOT_STICKY
        }

        val thread = HandlerThread("moxue-screen-projection").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler
        mediaProjection = projection

        // Android 14+ requires registering a callback BEFORE createVirtualDisplay.
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                Log.i(TAG, "MediaProjection stopped by system")
                mainHandler.post { terminateSession("系统屏幕共享已停止") }
            }
        }
        projectionCallback = callback
        try {
            projection.registerCallback(callback, handler)
        } catch (error: Throwable) {
            Log.w(TAG, "registerCallback failed", error)
            dispatchOnMain(request.onResult, Result.failure(error))
            terminateSession("屏幕采集注册失败")
            return START_NOT_STICKY
        }

        activeService.set(this)
        sessionLive.set(true)

        // Brief settle delay so the OS permission dialog fully dismisses before grabbing the frame.
        handler.postDelayed({ grabFrameFromLiveSession(request.onResult) }, INITIAL_SETTLE_DELAY_MS)
        return START_NOT_STICKY
    }

    private fun grabFrameFromLiveSession(onResult: (Result<Bitmap>) -> Unit) {
        val projection = mediaProjection
        val handler = workerHandler
        if (projection == null || handler == null) {
            dispatchOnMain(onResult, Result.failure(IllegalStateException("屏幕采集会话未就绪")))
            return
        }

        // Replace any previously waiting callback cleanly.
        frameCallback.getAndSet(onResult)?.let { previous ->
            dispatchOnMain(previous, Result.failure(IllegalStateException("已被新的截屏请求替代")))
        }
        capturingFrame.set(true)
        cancelFrameTimers(handler)

        try {
            val (width, height, densityDpi) = resolveDisplaySpec()
            if (width <= 0 || height <= 0) {
                settleFrame(Result.failure(IllegalStateException("无效屏幕尺寸: ${width}x${height}")))
                return
            }

            val sizeChanged = width != currentWidth || height != currentHeight || densityDpi != currentDensity
            if (imageReader == null || sizeChanged) {
                runCatching { imageReader?.setOnImageAvailableListener(null, null) }
                runCatching { imageReader?.close() }
                imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
                currentWidth = width
                currentHeight = height
                currentDensity = densityDpi
            }
            val reader = requireNotNull(imageReader)

            // Drain any stale queued frame before attaching.
            while (true) {
                val stale = runCatching { reader.acquireLatestImage() }.getOrNull() ?: break
                runCatching { stale.close() }
            }

            reader.setOnImageAvailableListener({ availableReader ->
                if (!capturingFrame.get()) {
                    runCatching { availableReader.acquireLatestImage()?.close() }
                    return@setOnImageAvailableListener
                }
                val image = runCatching { availableReader.acquireLatestImage() }.getOrNull()
                    ?: return@setOnImageAvailableListener
                val decoded = try {
                    decodeImageToBitmap(image, currentWidth, currentHeight)
                } catch (error: Throwable) {
                    Log.w(TAG, "Failed decoding MediaProjection frame", error)
                    settleFrame(Result.failure(error))
                    return@setOnImageAvailableListener
                } finally {
                    runCatching { image.close() }
                }
                if (decoded != null) {
                    settleFrame(Result.success(decoded))
                }
            }, handler)

            val existingDisplay = virtualDisplay
            if (existingDisplay == null) {
                virtualDisplay = projection.createVirtualDisplay(
                    "MoxueScreenCapture",
                    width,
                    height,
                    densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.surface,
                    null,
                    handler,
                )
            } else {
                if (sizeChanged) {
                    existingDisplay.resize(width, height, densityDpi)
                }
                existingDisplay.surface = reader.surface
            }

            // Nudge display compositor once if the screen is completely static.
            val nudge = Runnable {
                if (capturingFrame.get()) {
                    runCatching { virtualDisplay?.resize(currentWidth, currentHeight, currentDensity) }
                }
            }
            nudgeRunnable = nudge
            handler.postDelayed(nudge, STATIC_NUDGE_DELAY_MS)

            val timeout = Runnable {
                if (capturingFrame.get()) {
                    settleFrame(Result.failure(IllegalStateException("获取屏幕画面超时")))
                }
            }
            timeoutRunnable = timeout
            handler.postDelayed(timeout, CAPTURE_TIMEOUT_MS)
        } catch (error: Throwable) {
            Log.w(TAG, "VirtualDisplay frame grab failed", error)
            settleFrame(Result.failure(error))
            mainHandler.post { terminateSession("屏幕采集会话失效") }
        }
    }

    private fun decodeImageToBitmap(image: android.media.Image, width: Int, height: Int): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride.coerceAtLeast(1)
        val rowStride = plane.rowStride
        val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
        val paddedWidth = width + rowPadding / pixelStride
        val neededPaddedBytes = paddedWidth.toLong() * height.toLong() * pixelStride.toLong()
        return when {
            rowPadding == 0 -> {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    it.copyPixelsFromBuffer(buffer)
                }
            }
            buffer.remaining().toLong() >= neededPaddedBytes -> {
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(buffer)
                try {
                    Bitmap.createBitmap(padded, 0, 0, width, height)
                } finally {
                    padded.recycle()
                }
            }
            else -> {
                // Some GPU drivers omit trailing rowPadding on the last scanline.
                val rowBytes = width * pixelStride
                val packed = ByteArray(rowBytes * height)
                val rowScratch = ByteArray(rowBytes)
                for (row in 0 until height) {
                    val offset = row * rowStride
                    if (offset + rowBytes > buffer.limit()) break
                    buffer.position(offset)
                    buffer.get(rowScratch, 0, rowBytes)
                    System.arraycopy(rowScratch, 0, packed, row * rowBytes, rowBytes)
                }
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    it.copyPixelsFromBuffer(ByteBuffer.wrap(packed))
                }
            }
        }
    }

    private fun settleFrame(result: Result<Bitmap>) {
        if (!capturingFrame.compareAndSet(false, true) && !capturingFrame.compareAndSet(true, false)) {
            result.getOrNull()?.recycle()
            return
        }
        capturingFrame.set(false)
        workerHandler?.let(::cancelFrameTimers)
        // Detach surface immediately after grabbing 1 frame so idle mirroring costs 0 GPU/120Hz.
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.surface = null }
        val callback = frameCallback.getAndSet(null)
        if (callback != null) {
            dispatchOnMain(callback, result)
        } else {
            result.getOrNull()?.recycle()
        }
    }

    private fun cancelFrameTimers(handler: Handler) {
        nudgeRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        nudgeRunnable = null
        timeoutRunnable = null
    }

    private fun resolveDisplaySpec(): Triple<Int, Int, Int> {
        val windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val densityDpi = resources.displayMetrics.densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            Triple(bounds.width(), bounds.height(), densityDpi)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            Triple(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi.coerceAtLeast(densityDpi))
        }
    }

    private fun terminateSession(reason: String) {
        sessionLive.set(false)
        activeService.compareAndSet(this, null)
        releaseSessionResources(reason)
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun releaseSessionResources(reason: String) {
        capturingFrame.set(false)
        frameCallback.getAndSet(null)?.let { cb ->
            dispatchOnMain(cb, Result.failure(IllegalStateException(reason)))
        }
        workerHandler?.removeCallbacksAndMessages(null)
        nudgeRunnable = null
        timeoutRunnable = null
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.surface = null }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
        currentWidth = 0
        currentHeight = 0
        currentDensity = 0
        val projection = mediaProjection
        mediaProjection = null
        val callback = projectionCallback
        projectionCallback = null
        if (projection != null) {
            if (callback != null) runCatching { projection.unregisterCallback(callback) }
            runCatching { projection.stop() }
        }
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        terminateSession("应用已退出")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        sessionLive.set(false)
        activeService.compareAndSet(this, null)
        releaseSessionResources("截屏服务已终止")
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "跨应用快捷截屏",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "用于跨应用直给截屏并贴入墨学笔记"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, ScreenProjectionService::class.java).apply {
            action = ACTION_STOP_SESSION
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("墨学快捷截屏已就绪")
            .setContentText("再次点击截屏无需重复弹窗，退出墨学自动关闭")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, "停止快捷截屏", stopPendingIntent)
            .build()
    }

    companion object {
        private const val TAG = "ScreenProjectionService"
        private const val CHANNEL_ID = "moxue_screen_capture"
        private const val NOTIFICATION_ID = 4108
        private const val STOP_REQUEST_CODE = 4109
        private const val INITIAL_SETTLE_DELAY_MS = 320L
        private const val STATIC_NUDGE_DELAY_MS = 450L
        private const val CAPTURE_TIMEOUT_MS = 3200L

        internal const val ACTION_STOP_SESSION = "com.allient.folio.action.STOP_SCREEN_PROJECTION"
        internal const val ACTION_GRAB_REUSED = "com.allient.folio.action.GRAB_REUSED_PROJECTION"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val pendingStartRequest = AtomicReference<StartRequest?>(null)
        private val pendingReuseCallback = AtomicReference<((Result<Bitmap>) -> Unit)?>(null)
        private val activeService = AtomicReference<ScreenProjectionService?>(null)
        private val sessionLive = AtomicBoolean(false)

        private fun dispatchOnMain(callback: (Result<Bitmap>) -> Unit, result: Result<Bitmap>) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                callback(result)
            } else {
                mainHandler.post { callback(result) }
            }
        }

        /** True while a live MediaProjection session is ready for zero-dialog instant captures. */
        internal fun hasActiveSession(): Boolean =
            sessionLive.get() && activeService.get()?.mediaProjection != null

        /**
         * Starts a reusable MediaProjection session with the granted consent result and delivers
         * the first full-screen frame on the main thread.
         */
        internal fun requestCapture(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            onResult: (Result<Bitmap>) -> Unit,
        ) {
            val previous = pendingStartRequest.getAndSet(StartRequest(resultCode, resultData, onResult))
            if (previous != null) {
                dispatchOnMain(previous.onResult, Result.failure(IllegalStateException("已被新的截屏请求替代")))
            }
            try {
                val appContext = context.applicationContext
                ContextCompat.startForegroundService(
                    appContext,
                    Intent(appContext, ScreenProjectionService::class.java),
                )
            } catch (error: Throwable) {
                Log.w(TAG, "Unable to start ScreenProjectionService", error)
                val cancelled = pendingStartRequest.getAndSet(null)
                if (cancelled != null) {
                    dispatchOnMain(cancelled.onResult, Result.failure(error))
                }
            }
        }

        /**
         * Grabs a fresh full-screen frame immediately from the live MediaProjection session
         * without showing any OS consent dialog.
         */
        internal fun captureFromSession(
            context: Context,
            onResult: (Result<Bitmap>) -> Unit,
        ) {
            val live = activeService.get()
            val handler = live?.workerHandler
            if (live != null && live.mediaProjection != null && handler != null && sessionLive.get()) {
                handler.post { live.grabFrameFromLiveSession(onResult) }
                return
            }
            pendingReuseCallback.set(onResult)
            try {
                val appContext = context.applicationContext
                appContext.startService(
                    Intent(appContext, ScreenProjectionService::class.java).apply {
                        action = ACTION_GRAB_REUSED
                    },
                )
            } catch (error: Throwable) {
                pendingReuseCallback.getAndSet(null)?.let {
                    dispatchOnMain(it, Result.failure(error))
                }
            }
        }

        /** Releases any live projection session and removes the foreground notification. */
        internal fun stopSession(context: Context) {
            sessionLive.set(false)
            val live = activeService.getAndSet(null)
            if (live != null) {
                mainHandler.post { live.terminateSession("已停止快捷截屏") }
                return
            }
            runCatching {
                val appContext = context.applicationContext
                appContext.stopService(Intent(appContext, ScreenProjectionService::class.java))
            }
        }
    }
}
