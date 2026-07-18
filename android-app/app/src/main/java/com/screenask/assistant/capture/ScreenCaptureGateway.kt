package com.screenask.assistant.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class CaptureAuthorizationRequiredException : IllegalStateException(
    "请先允许屏问进行屏幕捕获，然后再试一次。"
)

class CaptureHandle internal constructor(private val cancelAction: () -> Unit) {
    fun cancel() = cancelAction()
}

/** Routes every regular screen capture through the active MediaProjection session. */
object ScreenCaptureGateway {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val nextRequestId = AtomicLong(1L)

    fun isCaptureSessionActive(): Boolean = ScreenCaptureService.hasPersistentSession()

    fun capture(
        context: Context,
        beforeFullScreenCapture: (() -> Unit)? = null,
        callback: (Result<Bitmap>) -> Unit
    ): CaptureHandle {
        val requestId = nextRequestId.getAndIncrement()
        val completed = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val appContext = context.applicationContext
        val startedAtMs = SystemClock.elapsedRealtime()

        fun finish(result: Result<Bitmap>) {
            if (!completed.compareAndSet(false, true) || cancelled.get()) {
                result.getOrNull()?.recycle()
                return
            }
            CaptureResultBus.unregister(requestId)
            val bitmap = result.getOrNull()
            if (bitmap != null) {
                Log.d(
                    PERF_TAG,
                    "projection capture request=$requestId delivered size=${bitmap.width}x${bitmap.height} " +
                        "in ${SystemClock.elapsedRealtime() - startedAtMs}ms"
                )
            } else {
                Log.w(
                    PERF_TAG,
                    "projection capture request=$requestId failed in " +
                        "${SystemClock.elapsedRealtime() - startedAtMs}ms: ${result.exceptionOrNull()?.message}"
                )
            }
            callback(result)
        }

        if (!isCaptureSessionActive()) {
            mainHandler.post { finish(Result.failure(CaptureAuthorizationRequiredException())) }
            return CaptureHandle { cancelled.set(true) }
        }

        CaptureResultBus.register(requestId, ::finish)
        mainHandler.post {
            if (cancelled.get()) return@post
            if (!isCaptureSessionActive()) {
                finish(Result.failure(CaptureAuthorizationRequiredException()))
                return@post
            }
            try {
                beforeFullScreenCapture?.invoke()
                Choreographer.getInstance().postFrameCallback {
                    mainHandler.postDelayed(
                        {
                            if (cancelled.get()) return@postDelayed
                            if (!isCaptureSessionActive()) {
                                finish(Result.failure(CaptureAuthorizationRequiredException()))
                            } else {
                                Log.d(PERF_TAG, "projection capture requested request=$requestId")
                                ScreenCaptureService.requestPersistentCapture(appContext, requestId)
                            }
                        },
                        FULL_SCREEN_AFTER_FRAME_DELAY_MS
                    )
                }
            } catch (error: Exception) {
                finish(Result.failure(error))
            }
        }

        return CaptureHandle {
            if (cancelled.compareAndSet(false, true)) {
                CaptureResultBus.unregister(requestId)
                ScreenCaptureService.cancelPersistentCapture(appContext, requestId)
            }
        }
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val FULL_SCREEN_AFTER_FRAME_DELAY_MS = 24L
}
