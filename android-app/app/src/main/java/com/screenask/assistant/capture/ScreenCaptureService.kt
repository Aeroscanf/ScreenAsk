package com.screenask.assistant.capture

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
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ScreenCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var captureHandler: Handler? = null

    private val stateLock = Any()
    private var keepSessionAlive = false
    private var pendingPersistentCapture = false
    private var pendingRequestId: Long? = null
    private var latestBitmap: Bitmap? = null
    private var latestBitmapUpdatedAt = 0L
    private var latestBitmapTimestampNanos = 0L
    private var pendingCaptureRequestedAtNanos = 0L
    private var pendingCaptureRequestedAtElapsedMs = 0L
    private var ignoreProjectionStop = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return when (intent?.action) {
            ACTION_CAPTURE -> {
                if (hasPersistentSession()) {
                    requestPersistentCapture(intent.requestIdOrNull())
                    START_STICKY
                } else {
                    startOneShotCapture(intent)
                }
            }

            ACTION_START_SESSION -> startPersistentSession(intent)
            ACTION_REQUEST_CAPTURE -> {
                if (!hasPersistentSession()) {
                    CaptureResultBus.dispatch(
                        intent.requestIdOrNull(),
                        Result.failure(IllegalStateException("Screen capture authorization is not active."))
                    )
                    START_NOT_STICKY
                } else {
                    requestPersistentCapture(intent.requestIdOrNull())
                    START_STICKY
                }
            }

            ACTION_CANCEL_CAPTURE -> {
                cancelPersistentCapture(intent.requestIdOrNull())
                START_STICKY
            }

            ACTION_STOP_SESSION -> {
                stopCaptureSession()
                START_NOT_STICKY
            }

            else -> {
                stopSelf()
                START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseCaptureResources(stopService = false)
        CaptureResultBus.failAll(IllegalStateException("Screen capture service stopped."))
    }

    private fun startOneShotCapture(intent: Intent): Int {
        try {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
            val resultData = intent.parcelableIntent(EXTRA_RESULT_DATA)
            val requestId = intent.requestIdOrNull()

            if (resultCode == Int.MIN_VALUE || resultData == null) {
                CaptureResultBus.dispatch(
                    requestId,
                    Result.failure(IllegalStateException("Screen capture permission result is missing."))
                )
                stopCaptureSession()
                return START_NOT_STICKY
            }

            synchronized(stateLock) {
                keepSessionAlive = false
                pendingPersistentCapture = false
                pendingRequestId = requestId
                pendingCaptureRequestedAtNanos = 0L
                pendingCaptureRequestedAtElapsedMs = 0L
            }
            startAsForeground()
            startCapture(resultCode, resultData)
        } catch (error: Exception) {
            CaptureResultBus.dispatch(intent.requestIdOrNull(), Result.failure(error))
            stopCaptureSession()
        }
        return START_NOT_STICKY
    }

    private fun startPersistentSession(intent: Intent): Int {
        try {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Int.MIN_VALUE)
            val resultData = intent.parcelableIntent(EXTRA_RESULT_DATA)
            val requestId = intent.requestIdOrNull()

            if (resultCode == Int.MIN_VALUE || resultData == null) {
                CaptureResultBus.dispatch(
                    requestId,
                    Result.failure(IllegalStateException("Screen capture permission result is missing."))
                )
                stopCaptureSession()
                return START_NOT_STICKY
            }

            releaseCaptureResources(stopService = false)
            CaptureSessionBus.update(CaptureSessionState.STARTING)
            synchronized(stateLock) {
                keepSessionAlive = true
                pendingPersistentCapture = intent.getBooleanExtra(EXTRA_CAPTURE_IMMEDIATELY, false)
                pendingRequestId = if (pendingPersistentCapture) requestId else null
                pendingCaptureRequestedAtNanos =
                    if (pendingPersistentCapture) System.nanoTime() else 0L
                pendingCaptureRequestedAtElapsedMs =
                    if (pendingPersistentCapture) SystemClock.elapsedRealtime() else 0L
            }
            startAsForeground()
            startCapture(resultCode, resultData)
        } catch (error: Exception) {
            CaptureResultBus.dispatch(intent.requestIdOrNull(), Result.failure(error))
            stopCaptureSession(CaptureSessionState.ERROR)
        }
        return START_STICKY
    }

    private fun startAsForeground() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Screen capture",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val notification: Notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(com.screenask.assistant.R.drawable.ic_screenask_mark)
            .setContentTitle("屏问")
            .setContentText(
                if (synchronized(stateLock) { keepSessionAlive }) {
                    "截图授权已开启"
                } else {
                    "正在捕获当前屏幕"
                }
            )
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        projection = projectionManager.getMediaProjection(resultCode, resultData)
            ?: throw IllegalStateException("MediaProjection session could not be created.")
        ignoreProjectionStop = false

        val captureMetrics = resolveCaptureMetrics()
        val width = captureMetrics.width
        val height = captureMetrics.height
        val density = captureMetrics.densityDpi
        Log.d(PERF_TAG, "capture setup size=${width}x${height} density=$density")

        handlerThread = HandlerThread("screen-capture").also { it.start() }
        val handler = Handler(handlerThread!!.looper)
        captureHandler = handler

        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (ignoreProjectionStop) {
                    return
                }
                CaptureResultBus.dispatch(
                    takePendingRequestId(),
                    Result.failure(IllegalStateException("Screen capture session ended."))
                )
                stopCaptureSession(CaptureSessionState.STOPPED_BY_SYSTEM)
            }
        }.also { callback ->
            projection?.registerCallback(callback, handler)
        }

        imageReader = createImageReader(width, height, handler)

        virtualDisplay = projection?.createVirtualDisplay(
            "ScreenAskCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )

        markPersistentSessionActive(isPersistent = keepSessionAlive)
        if (keepSessionAlive) {
            CaptureSessionBus.update(CaptureSessionState.ACTIVE)
        }

        handler.postDelayed({
            if (projection == null) {
                return@postDelayed
            }

            val shouldTimeout = synchronized(stateLock) {
                if (keepSessionAlive) {
                    pendingPersistentCapture && latestBitmap == null
                } else {
                    latestBitmap == null
                }
            }

            if (shouldTimeout) {
                CaptureResultBus.dispatch(
                    takePendingRequestId(),
                    Result.failure(IllegalStateException("Timed out while capturing the screen."))
                )
                stopCaptureSession(CaptureSessionState.ERROR)
            }
        }, 8000L)
    }

    private fun handleImageAvailable(image: Image) {
        val persistentSession = synchronized(stateLock) { keepSessionAlive }
        if (!persistentSession) {
            val bitmap = image.toBitmap()
            val result = validateOneShotCapture(bitmap)
            CaptureResultBus.dispatch(takePendingRequestId(), result)
            stopCaptureSession()
            return
        }

        val now = SystemClock.elapsedRealtime()
        val frameTimestampNanos = image.timestamp
        val shouldCaptureCurrentFrame: Boolean
        val shouldRefreshCache: Boolean
        val currentLatestTimestampNanos: Long

        synchronized(stateLock) {
            shouldCaptureCurrentFrame = pendingPersistentCapture
            currentLatestTimestampNanos = latestBitmapTimestampNanos
            shouldRefreshCache =
                shouldCaptureCurrentFrame ||
                    latestBitmap == null ||
                    now - latestBitmapUpdatedAt >= PASSIVE_CACHE_REFRESH_INTERVAL_MS
        }

        if (!shouldRefreshCache || frameTimestampNanos <= currentLatestTimestampNanos) {
            return
        }

        val bitmap = image.toBitmap()
        val analysis = CapturedFrameInspector.inspect(bitmap)
        logFrameAnalysis("persistent_live", bitmap, analysis)
        val dispatchBitmap: Bitmap?
        val oldBitmap: Bitmap?
        val requestTimestampNanos: Long
        val requestTimestampElapsedMs: Long
        var dispatchRequestId: Long? = null

        synchronized(stateLock) {
            requestTimestampNanos = pendingCaptureRequestedAtNanos
            requestTimestampElapsedMs = pendingCaptureRequestedAtElapsedMs
            oldBitmap = latestBitmap
            latestBitmap = bitmap
            latestBitmapUpdatedAt = now
            latestBitmapTimestampNanos = frameTimestampNanos
            dispatchBitmap =
                if (
                    pendingPersistentCapture &&
                    frameTimestampNanos >= requestTimestampNanos &&
                    !analysis.isProbablyProtectedContent &&
                    !analysis.isProbablyBlankFrame &&
                    !analysis.isProbablyLowQualityCapture
                ) {
                    pendingPersistentCapture = false
                    dispatchRequestId = pendingRequestId
                    pendingRequestId = null
                    pendingCaptureRequestedAtNanos = 0L
                    pendingCaptureRequestedAtElapsedMs = 0L
                    bitmap.safeCopy()
                } else {
                    null
                }
        }

        oldBitmap?.takeIf { it !== bitmap }?.recycle()
        dispatchBitmap?.let {
            val latencyMs =
                if (requestTimestampElapsedMs > 0L) {
                    SystemClock.elapsedRealtime() - requestTimestampElapsedMs
                } else {
                    -1L
                }
            Log.d(
                PERF_TAG,
                "persistent capture delivered from fresh frame in ${latencyMs}ms"
            )
            CaptureResultBus.dispatch(dispatchRequestId, Result.success(it))
        }
    }

    private fun requestPersistentCapture(requestId: Long?) {
        val requestTimestampNanos = System.nanoTime()
        val requestTimestampElapsedMs = SystemClock.elapsedRealtime()
        Log.d(PERF_TAG, "persistent capture requested request=$requestId")
        synchronized(stateLock) {
            latestBitmap?.recycle()
            latestBitmap = null
            latestBitmapUpdatedAt = 0L
            latestBitmapTimestampNanos = 0L
            pendingPersistentCapture = true
            pendingRequestId = requestId
            pendingCaptureRequestedAtNanos = requestTimestampNanos
            pendingCaptureRequestedAtElapsedMs = requestTimestampElapsedMs
        }

        captureHandler?.post {
            refreshCaptureSurfaceIfNeeded()
            tryCaptureBufferedFrame()
        }

        captureHandler?.postDelayed({
            var requestStartedAtMs = 0L
            val fallbackResult: Pair<Long?, Result<Bitmap>>? = synchronized(stateLock) {
                if (!pendingPersistentCapture) {
                    null
                } else {
                    requestStartedAtMs = pendingCaptureRequestedAtElapsedMs
                    val bitmap = latestBitmap
                    if (bitmap == null) {
                        null
                    } else {
                        val requestIdForFallback = pendingRequestId
                        val age = SystemClock.elapsedRealtime() - latestBitmapUpdatedAt
                        val isFreshFrame = latestBitmapTimestampNanos >= pendingCaptureRequestedAtNanos
                        val analysis = CapturedFrameInspector.inspect(bitmap)
                        logFrameAnalysis("persistent_fallback", bitmap, analysis)
                        if (age > PERSISTENT_CAPTURE_CACHE_MAX_AGE_MS) {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.failure(
                                IllegalStateException("Timed out while capturing the screen.")
                            )
                        } else if (!isFreshFrame) {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.failure(
                                IllegalStateException(FRESH_FRAME_MESSAGE)
                            )
                        } else if (analysis.isProbablyProtectedContent) {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.failure(
                                IllegalStateException(PROTECTED_CONTENT_MESSAGE)
                            )
                        } else if (analysis.isProbablyBlankFrame) {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.failure(
                                IllegalStateException(BLANK_FRAME_MESSAGE)
                            )
                        } else if (analysis.isProbablyLowQualityCapture) {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.failure(
                                IllegalStateException(BLURRY_FRAME_MESSAGE)
                            )
                        } else {
                            pendingPersistentCapture = false
                            pendingRequestId = null
                            pendingCaptureRequestedAtNanos = 0L
                            pendingCaptureRequestedAtElapsedMs = 0L
                            requestIdForFallback to Result.success(bitmap.safeCopy())
                        }
                    }
                }
            }

            fallbackResult?.let { (requestIdForFallback, result) ->
                val latencyMs =
                    if (requestStartedAtMs > 0L) {
                        SystemClock.elapsedRealtime() - requestStartedAtMs
                    } else {
                        -1L
                    }
                if (result.isSuccess) {
                    Log.d(PERF_TAG, "persistent capture delivered from fallback in ${latencyMs}ms")
                } else {
                    Log.w(
                        PERF_TAG,
                        "persistent capture fallback failed in ${latencyMs}ms: ${result.exceptionOrNull()?.message}"
                    )
                }
                CaptureResultBus.dispatch(requestIdForFallback, result)
            }
        }, REQUEST_FALLBACK_DELAY_MS)
    }

    private fun tryCaptureBufferedFrame() {
        val reader = imageReader ?: return
        val image = reader.acquireLatestImage() ?: return
        try {
            handleImageAvailable(image)
        } catch (error: Exception) {
            handleCaptureError(error)
        } finally {
            image.close()
        }
    }

    private fun handleCaptureError(error: Exception) {
        val persistentSession = synchronized(stateLock) { keepSessionAlive }
        if (!persistentSession) {
            CaptureResultBus.dispatch(takePendingRequestId(), Result.failure(error))
            stopCaptureSession()
            return
        }

        val requestId = synchronized(stateLock) {
            if (pendingPersistentCapture) {
                pendingPersistentCapture = false
                val pendingId = pendingRequestId
                pendingRequestId = null
                pendingCaptureRequestedAtNanos = 0L
                pendingCaptureRequestedAtElapsedMs = 0L
                pendingId
            } else {
                null
            }
        }

        if (requestId != null) {
            Log.w(PERF_TAG, "persistent capture failed: ${error.message}", error)
            CaptureResultBus.dispatch(requestId, Result.failure(error))
        }
    }

    private fun cancelPersistentCapture(requestId: Long?) {
        if (requestId == null) return
        synchronized(stateLock) {
            if (pendingPersistentCapture && pendingRequestId == requestId) {
                pendingPersistentCapture = false
                pendingRequestId = null
                pendingCaptureRequestedAtNanos = 0L
                pendingCaptureRequestedAtElapsedMs = 0L
            }
        }
    }

    private fun stopCaptureSession(state: CaptureSessionState = CaptureSessionState.INACTIVE) {
        releaseCaptureResources(stopService = true, terminalState = state)
    }

    private fun releaseCaptureResources(
        stopService: Boolean,
        terminalState: CaptureSessionState = CaptureSessionState.INACTIVE
    ) {
        try {
            projectionCallback?.let { projection?.unregisterCallback(it) }
        } catch (_: Exception) {
        }

        projectionCallback = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        ignoreProjectionStop = true
        projection?.stop()
        projection = null
        captureHandler?.removeCallbacksAndMessages(null)
        captureHandler = null
        handlerThread?.quitSafely()
        handlerThread = null

        val pendingRequestIdToFail = synchronized(stateLock) {
            val pendingId = pendingRequestId
            keepSessionAlive = false
            pendingPersistentCapture = false
            pendingRequestId = null
            latestBitmap?.recycle()
            latestBitmap = null
            latestBitmapUpdatedAt = 0L
            latestBitmapTimestampNanos = 0L
            pendingCaptureRequestedAtNanos = 0L
            pendingCaptureRequestedAtElapsedMs = 0L
            pendingId
        }

        pendingRequestIdToFail?.let { requestId ->
            CaptureResultBus.dispatch(
                requestId,
                Result.failure(IllegalStateException("Screen capture session stopped."))
            )
        }
        markPersistentSessionActive(isPersistent = false)
        CaptureSessionBus.update(terminalState)
        stopForeground(STOP_FOREGROUND_REMOVE)

        if (stopService) {
            stopSelf()
        }
    }

    private fun Bitmap.safeCopy(): Bitmap {
        return copy(config ?: Bitmap.Config.ARGB_8888, false)
    }

    private fun takePendingRequestId(): Long? = synchronized(stateLock) {
        val requestId = pendingRequestId
        pendingRequestId = null
        requestId
    }

    private fun createImageReader(width: Int, height: Int, handler: Handler): ImageReader {
        return ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2).also { reader ->
            reader.setOnImageAvailableListener({ source ->
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    handleImageAvailable(image)
                } catch (error: Exception) {
                    handleCaptureError(error)
                } finally {
                    image.close()
                }
            }, handler)
        }
    }

    private fun refreshCaptureSurfaceIfNeeded() {
        val display = virtualDisplay ?: return
        val handler = captureHandler ?: return
        val currentReader = imageReader ?: return
        val metrics = resolveCaptureMetrics()
        if (
            currentReader.width == metrics.width &&
            currentReader.height == metrics.height
        ) {
            return
        }

        Log.d(PERF_TAG, "capture resize size=${metrics.width}x${metrics.height} density=${metrics.densityDpi}")
        val replacement = createImageReader(metrics.width, metrics.height, handler)
        display.resize(metrics.width, metrics.height, metrics.densityDpi)
        display.surface = replacement.surface
        imageReader = replacement
        currentReader.close()
    }

    private fun validateOneShotCapture(bitmap: Bitmap): Result<Bitmap> {
        val analysis = CapturedFrameInspector.inspect(bitmap)
        logFrameAnalysis("one_shot", bitmap, analysis)
        if (!analysis.isProbablyProtectedContent) {
            if (analysis.isProbablyLowQualityCapture) {
                bitmap.recycle()
                return Result.failure(IllegalStateException(BLURRY_FRAME_MESSAGE))
            }
            return Result.success(bitmap)
        }

        bitmap.recycle()
        return Result.failure(IllegalStateException(PROTECTED_CONTENT_MESSAGE))
    }

    private fun logFrameAnalysis(
        source: String,
        bitmap: Bitmap,
        analysis: CapturedFrameAnalysis
    ) {
        Log.d(
            PERF_TAG,
            "frame source=$source size=${bitmap.width}x${bitmap.height} " +
                "contrast=${analysis.contrast} edge=${analysis.averageEdgeDelta} " +
                "strongEdgeRatio=${analysis.strongEdgeRatio} activeEdgeCoverage=${analysis.activeEdgeCoverage} " +
                "blank=${analysis.isProbablyBlankFrame} " +
                "protected=${analysis.isProbablyProtectedContent} blurry=${analysis.isProbablyBlurry} " +
                "enhance=${analysis.needsOcrEnhancement} lowQuality=${analysis.isProbablyLowQualityCapture}"
        )
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * width

        val paddedBitmap = Bitmap.createBitmap(
            width + rowPadding / pixelStride,
            height,
            Bitmap.Config.ARGB_8888
        )
        paddedBitmap.copyPixelsFromBuffer(buffer)
        if (rowPadding == 0) {
            return paddedBitmap
        }

        val croppedBitmap = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
        paddedBitmap.recycle()
        return croppedBitmap
    }

    @Suppress("DEPRECATION")
    private fun resolveCaptureMetrics(): CaptureMetrics {
        val fallbackMetrics = resources.displayMetrics
        val fallbackDensity = resources.configuration.densityDpi
            .takeIf { it > 0 }
            ?: fallbackMetrics.densityDpi
        val display = getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: return CaptureMetrics(
                width = fallbackMetrics.widthPixels,
                height = fallbackMetrics.heightPixels,
                densityDpi = fallbackDensity
            )

        return runCatching {
            val realMetrics = DisplayMetrics()
            display.getRealMetrics(realMetrics)
            CaptureMetrics(
                width = realMetrics.widthPixels.takeIf { it > 0 } ?: fallbackMetrics.widthPixels,
                height = realMetrics.heightPixels.takeIf { it > 0 } ?: fallbackMetrics.heightPixels,
                densityDpi = realMetrics.densityDpi.takeIf { it > 0 } ?: fallbackDensity
            )
        }.getOrElse {
            CaptureMetrics(
                width = fallbackMetrics.widthPixels,
                height = fallbackMetrics.heightPixels,
                densityDpi = fallbackDensity
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.parcelableIntent(key: String): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(key, Intent::class.java)
        } else {
            getParcelableExtra(key)
        }
    }

    private fun Intent.requestIdOrNull(): Long? =
        getLongExtra(EXTRA_REQUEST_ID, NO_REQUEST_ID).takeIf { it != NO_REQUEST_ID }

    companion object {
        private const val NOTIFICATION_CHANNEL_ID = "screenask_capture"
        private const val NOTIFICATION_ID = 1001
        private const val REQUEST_FALLBACK_DELAY_MS = 160L
        private const val PASSIVE_CACHE_REFRESH_INTERVAL_MS = 400L
        private const val PERSISTENT_CAPTURE_CACHE_MAX_AGE_MS = 30_000L
        private const val PERF_TAG = "ScreenAskPerf"
        private const val FRESH_FRAME_MESSAGE =
            "\u672a\u80fd\u83b7\u53d6\u5230\u5f53\u524d\u754c\u9762\u7684\u65b0\u622a\u56fe\uff0c\u8bf7\u7a0d\u5019\u91cd\u8bd5\u3002"
        private const val BLANK_FRAME_MESSAGE =
            "\u622a\u53d6\u5230\u7684\u753b\u9762\u4e3a\u7a7a\u767d\uff0c\u8bf7\u7b49\u9875\u9762\u7a33\u5b9a\u540e\u518d\u8bd5\u4e00\u6b21\u3002"
        private const val BLURRY_FRAME_MESSAGE =
            "\u622a\u53d6\u5230\u7684\u753b\u9762\u7ec6\u8282\u8fc7\u5c11\uff0c\u7591\u4f3c\u5f53\u524d App \u901a\u8fc7\u7cfb\u7edf\u622a\u56fe\u8fd4\u56de\u4e86\u964d\u8d28\u753b\u9762\uff0c\u8bf7\u5c1d\u8bd5\u505c\u987f\u540e\u91cd\u8bd5\u3001\u653e\u5927\u5185\u5bb9\u540e\u518d\u622a\uff0c\u6216\u6539\u7528\u975e\u5168\u5c4f\u9875\u9762\u3002"
        private const val PROTECTED_CONTENT_MESSAGE =
            "\u5f53\u524d App \u7981\u6b62\u7cfb\u7edf\u622a\u56fe\u6216\u4f7f\u7528\u4e86\u53d7\u4fdd\u62a4\u5185\u5bb9\uff0c\u7cfb\u7edf\u53ea\u80fd\u8fd4\u56de\u7a7a\u767d\u6216\u9ed1\u5c4f\u753b\u9762\u3002"

        const val ACTION_CAPTURE = "com.screenask.assistant.capture.ACTION_CAPTURE"
        const val ACTION_START_SESSION = "com.screenask.assistant.capture.ACTION_START_SESSION"
        const val ACTION_REQUEST_CAPTURE = "com.screenask.assistant.capture.ACTION_REQUEST_CAPTURE"
        const val ACTION_CANCEL_CAPTURE = "com.screenask.assistant.capture.ACTION_CANCEL_CAPTURE"
        const val ACTION_STOP_SESSION = "com.screenask.assistant.capture.ACTION_STOP_SESSION"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_CAPTURE_IMMEDIATELY = "extra_capture_immediately"
        const val EXTRA_REQUEST_ID = "extra_request_id"
        private const val NO_REQUEST_ID = -1L

        @Volatile
        private var persistentSessionActive = false

        fun hasPersistentSession(): Boolean = persistentSessionActive

        fun startPersistentSession(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            captureImmediately: Boolean = true,
            requestId: Long? = null
        ) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START_SESSION
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_CAPTURE_IMMEDIATELY, captureImmediately)
                requestId?.let { putExtra(EXTRA_REQUEST_ID, it) }
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun requestPersistentCapture(context: Context, requestId: Long) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_REQUEST_CAPTURE
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelPersistentCapture(context: Context, requestId: Long) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_CANCEL_CAPTURE
                putExtra(EXTRA_REQUEST_ID, requestId)
            }
            context.startService(intent)
        }

        fun stopPersistentSession(context: Context) {
            val intent = Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_STOP_SESSION
            }
            context.startService(intent)
        }

        private fun markPersistentSessionActive(isPersistent: Boolean) {
            persistentSessionActive = isPersistent
        }
    }

    private data class CaptureMetrics(
        val width: Int,
        val height: Int,
        val densityDpi: Int
    )
}
