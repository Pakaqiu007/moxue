package com.allient.folio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Short-lived foreground service required on Android 10+ (and strictly enforced on Android 14+
 * with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`) to obtain a [MediaProjection], capture a
 * single full-device frame via [ImageReader], and stop itself immediately afterward.
 *
 * Requires in `AndroidManifest.xml`:
 * - `<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />`
 * - `<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />`
 * - `<service android:name=".ScreenProjectionService" android:exported="false" android:foregroundServiceType="mediaProjection" />`
 */
class ScreenProjectionService : Service() {

    private data class CaptureRequest(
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
    private var activeRequest: CaptureRequest? = null
    private val settled = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val request = pendingRequest.getAndSet(null)
        if (request == null) {
            stopSelf(startId)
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
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Clean up any stale in-flight attempt before starting this one.
        releaseCaptureResources()
        activeRequest = request
        settled.set(false)

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        val projection = try {
            projectionManager?.getMediaProjection(request.resultCode, request.resultData)
        } catch (error: Throwable) {
            Log.w(TAG, "getMediaProjection failed", error)
            complete(Result.failure(error))
            return START_NOT_STICKY
        }
        if (projection == null) {
            complete(Result.failure(IllegalStateException("无法创建系统屏幕采集会话")))
            return START_NOT_STICKY
        }
        mediaProjection = projection

        val thread = HandlerThread("moxue-screen-projection").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler

        // Android 14+ requires registering a callback BEFORE createVirtualDisplay.
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                complete(Result.failure(IllegalStateException("系统屏幕共享已停止")))
            }
        }
        projectionCallback = callback
        try {
            projection.registerCallback(callback, handler)
        } catch (error: Throwable) {
            Log.w(TAG, "registerCallback failed", error)
            complete(Result.failure(error))
            return START_NOT_STICKY
        }

        // Brief settle delay so the OS permission dialog fully dismisses before the frame is grabbed.
        handler.postDelayed({ beginFrameGrab(projection, handler) }, CAPTURE_SETTLE_DELAY_MS)
        handler.postDelayed({
            complete(Result.failure(IllegalStateException("获取屏幕画面超时，请重试")))
        }, CAPTURE_TIMEOUT_MS)

        return START_NOT_STICKY
    }

    private fun beginFrameGrab(projection: MediaProjection, handler: Handler) {
        if (settled.get()) return
        try {
            val (width, height, densityDpi) = resolveDisplaySpec()
            if (width <= 0 || height <= 0) {
                complete(Result.failure(IllegalStateException("无效屏幕尺寸: ${width}x${height}")))
                return
            }
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ availableReader ->
                if (settled.get()) return@setOnImageAvailableListener
                val image = try {
                    availableReader.acquireLatestImage()
                } catch (_: Throwable) {
                    null
                } ?: return@setOnImageAvailableListener

                val captured = try {
                    val plane = image.planes.firstOrNull()
                    if (plane == null) {
                        null
                    } else {
                        val buffer = plane.buffer
                        val pixelStride = plane.pixelStride.coerceAtLeast(1)
                        val rowStride = plane.rowStride
                        val rowPadding = (rowStride - pixelStride * width).coerceAtLeast(0)
                        val paddedWidth = width + rowPadding / pixelStride
                        val neededPaddedBytes = paddedWidth.toLong() * height.toLong() * pixelStride.toLong()
                        when {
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
                                    it.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(packed))
                                }
                            }
                        }
                    }
                } catch (error: Throwable) {
                    Log.w(TAG, "Failed decoding MediaProjection frame", error)
                    complete(Result.failure(error))
                    return@setOnImageAvailableListener
                } finally {
                    runCatching { image.close() }
                }

                if (captured != null) {
                    complete(Result.success(captured))
                }
            }, handler)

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
        } catch (error: Throwable) {
            Log.w(TAG, "createVirtualDisplay failed", error)
            complete(Result.failure(error))
        }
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

    private fun complete(result: Result<Bitmap>) {
        if (!settled.compareAndSet(false, true)) {
            result.getOrNull()?.recycle()
            return
        }
        val request = activeRequest
        activeRequest = null
        releaseCaptureResources()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
        if (request != null) {
            dispatchOnMain(request.onResult, result)
        } else {
            result.getOrNull()?.recycle()
        }
    }

    private fun releaseCaptureResources() {
        workerHandler?.removeCallbacksAndMessages(null)
        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { imageReader?.close() }
        imageReader = null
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

    override fun onDestroy() {
        val remaining = activeRequest
        if (remaining != null && settled.compareAndSet(false, true)) {
            activeRequest = null
            dispatchOnMain(remaining.onResult, Result.failure(IllegalStateException("截屏服务已终止")))
        }
        releaseCaptureResources()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "跨应用截屏",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "用于跨应用截取屏幕画面并贴入墨学笔记"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("墨学正在截屏")
            .setContentText("正在获取屏幕画面，完成后自动关闭")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setSilent(true)
            .build()

    companion object {
        private const val TAG = "ScreenProjectionService"
        private const val CHANNEL_ID = "moxue_screen_capture"
        private const val NOTIFICATION_ID = 4108
        private const val CAPTURE_SETTLE_DELAY_MS = 350L
        private const val CAPTURE_TIMEOUT_MS = 4500L

        private val mainHandler = Handler(Looper.getMainLooper())
        private val pendingRequest = AtomicReference<CaptureRequest?>(null)

        private fun dispatchOnMain(callback: (Result<Bitmap>) -> Unit, result: Result<Bitmap>) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                callback(result)
            } else {
                mainHandler.post { callback(result) }
            }
        }

        /**
         * Starts [ScreenProjectionService] to grab a single full-device frame from the granted
         * MediaProjection permission result and deliver it on the main thread.
         */
        internal fun requestCapture(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            onResult: (Result<Bitmap>) -> Unit,
        ) {
            val previous = pendingRequest.getAndSet(CaptureRequest(resultCode, resultData, onResult))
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
                val cancelled = pendingRequest.getAndSet(null)
                if (cancelled != null) {
                    dispatchOnMain(cancelled.onResult, Result.failure(error))
                }
            }
        }
    }
}
