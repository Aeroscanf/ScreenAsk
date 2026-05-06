package com.screenask.assistant.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer

object ScreenCaptureGateway {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun isAccessibilityCaptureReady(context: Context): Boolean {
        return ScreenAskAccessibilityService.isReady(context)
    }

    fun capture(
        context: Context,
        beforeFullScreenCapture: (() -> Unit)? = null,
        callback: (Result<Bitmap>) -> Unit
    ) {
        val appContext = context.applicationContext
        val startedAtMs = SystemClock.elapsedRealtime()
        val service = ScreenAskAccessibilityService.active()
        if (service == null) {
            callback(
                Result.failure(
                    IllegalStateException("请先在系统无障碍设置中开启“屏问”，用于快速截取当前屏幕。")
                )
            )
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val windowId = service.findBestTargetWindowId(appContext.packageName)
            if (windowId != null) {
                Log.d(PERF_TAG, "accessibility window capture requested windowId=$windowId")
                service.captureWindow(windowId) { result ->
                    if (result.isSuccess) {
                        logCaptureFinished("accessibility_window", startedAtMs, result)
                        callback(result)
                    } else {
                        Log.w(
                            PERF_TAG,
                            "accessibility window capture failed, falling back to display: " +
                                result.exceptionOrNull()?.message
                        )
                        captureDisplayAfterOverlayHide(service, beforeFullScreenCapture, startedAtMs, callback)
                    }
                }
                return
            }
        }

        captureDisplayAfterOverlayHide(service, beforeFullScreenCapture, startedAtMs, callback)
    }

    private fun captureDisplayAfterOverlayHide(
        service: ScreenAskAccessibilityService,
        beforeFullScreenCapture: (() -> Unit)?,
        startedAtMs: Long,
        callback: (Result<Bitmap>) -> Unit
    ) {
        Log.d(PERF_TAG, "accessibility display capture requested")
        mainHandler.post {
            if (beforeFullScreenCapture == null) {
                service.captureDisplay { result ->
                    logCaptureFinished("accessibility_display", startedAtMs, result)
                    callback(result)
                }
                return@post
            }

            beforeFullScreenCapture.invoke()
            Choreographer.getInstance().postFrameCallback {
                mainHandler.postDelayed(
                    {
                        service.captureDisplay { result ->
                            logCaptureFinished("accessibility_display", startedAtMs, result)
                            callback(result)
                        }
                    },
                    FULL_SCREEN_AFTER_FRAME_DELAY_MS
                )
            }
        }
    }

    private fun logCaptureFinished(source: String, startedAtMs: Long, result: Result<Bitmap>) {
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        val bitmap = result.getOrNull()
        if (bitmap != null) {
            Log.d(
                PERF_TAG,
                "capture source=$source delivered size=${bitmap.width}x${bitmap.height} in ${elapsedMs}ms"
            )
        } else {
            Log.w(
                PERF_TAG,
                "capture source=$source failed in ${elapsedMs}ms: ${result.exceptionOrNull()?.message}"
            )
        }
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val FULL_SCREEN_AFTER_FRAME_DELAY_MS = 24L
}
