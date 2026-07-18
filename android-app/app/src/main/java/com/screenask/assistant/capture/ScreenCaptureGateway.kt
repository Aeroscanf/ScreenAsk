package com.screenask.assistant.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.util.concurrent.atomic.AtomicBoolean

class CaptureAuthorizationRequiredException : IllegalStateException(
    "请先开启屏问的清晰截图服务，然后再试一次。"
)

class CaptureHandle internal constructor(private val cancelAction: () -> Unit) {
    fun cancel() = cancelAction()
}

/** Routes regular captures through Android's high-fidelity accessibility screenshot APIs. */
object ScreenCaptureGateway {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun availability(context: Context): CaptureAvailability =
        ScreenAskAccessibilityService.availability(context.applicationContext)

    fun isAccessibilityCaptureReady(context: Context): Boolean =
        ScreenAskAccessibilityService.isEnabledOrConnecting(context.applicationContext)

    fun capture(
        context: Context,
        beforeFullScreenCapture: (() -> Unit)? = null,
        callback: (Result<Bitmap>) -> Unit
    ): CaptureHandle {
        val appContext = context.applicationContext
        val startedAtMs = SystemClock.elapsedRealtime()
        val completed = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)

        fun finish(result: Result<Bitmap>) {
            if (!completed.compareAndSet(false, true) || cancelled.get()) {
                result.getOrNull()?.recycle()
                return
            }
            val bitmap = result.getOrNull()
            if (bitmap != null) {
                Log.d(
                    PERF_TAG,
                    "accessibility capture delivered size=${bitmap.width}x${bitmap.height} " +
                        "in ${SystemClock.elapsedRealtime() - startedAtMs}ms"
                )
            } else {
                Log.w(
                    PERF_TAG,
                    "accessibility capture failed in ${SystemClock.elapsedRealtime() - startedAtMs}ms: " +
                        result.exceptionOrNull()?.message
                )
            }
            callback(result)
        }

        fun captureWithService(service: ScreenAskAccessibilityService) {
            if (cancelled.get()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val windowId = service.findBestTargetWindowId(appContext.packageName)
                if (windowId != null) {
                    Log.d(PERF_TAG, "accessibility window capture requested windowId=$windowId")
                    service.captureWindow(windowId) { result ->
                        if (result.isSuccess) {
                            finish(result)
                        } else {
                            Log.w(
                                PERF_TAG,
                                "window capture failed; falling back to display: ${result.exceptionOrNull()?.message}"
                            )
                            captureDisplayAfterOverlayHide(
                                service,
                                beforeFullScreenCapture,
                                cancelled,
                                ::finish
                            )
                        }
                    }
                    return
                }
            }
            captureDisplayAfterOverlayHide(service, beforeFullScreenCapture, cancelled, ::finish)
        }

        when (availability(appContext)) {
            CaptureAvailability.DISABLED -> {
                mainHandler.post {
                    finish(Result.failure(CaptureAuthorizationRequiredException()))
                }
            }

            CaptureAvailability.ENABLED_CONNECTING -> {
                Log.d(PERF_TAG, "accessibility enabled; waiting for service connection")
                ScreenAskAccessibilityService.awaitConnection(appContext) { service ->
                    if (service == null) {
                        finish(
                            Result.failure(
                                IllegalStateException("清晰截图服务正在连接，请稍候两秒后重试；无需重新开启。")
                            )
                        )
                    } else {
                        captureWithService(service)
                    }
                }
            }

            CaptureAvailability.CONNECTED -> {
                val service = ScreenAskAccessibilityService.active()
                if (service == null) {
                    finish(Result.failure(IllegalStateException("清晰截图服务正在重连，请稍后重试。")))
                } else {
                    captureWithService(service)
                }
            }
        }

        return CaptureHandle { cancelled.set(true) }
    }

    private fun captureDisplayAfterOverlayHide(
        service: ScreenAskAccessibilityService,
        beforeFullScreenCapture: (() -> Unit)?,
        cancelled: AtomicBoolean,
        finish: (Result<Bitmap>) -> Unit
    ) {
        mainHandler.post {
            if (cancelled.get()) return@post
            try {
                if (beforeFullScreenCapture == null) {
                    service.captureDisplay(finish)
                    return@post
                }
                beforeFullScreenCapture.invoke()
                Choreographer.getInstance().postFrameCallback {
                    mainHandler.postDelayed(
                        {
                            if (!cancelled.get()) service.captureDisplay(finish)
                        },
                        FULL_SCREEN_AFTER_FRAME_DELAY_MS
                    )
                }
            } catch (error: Exception) {
                finish(Result.failure(error))
            }
        }
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val FULL_SCREEN_AFTER_FRAME_DELAY_MS = 24L
}
