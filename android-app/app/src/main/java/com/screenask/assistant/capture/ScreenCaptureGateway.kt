package com.screenask.assistant.capture

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
        prepareCapture: CapturePreparation? = null,
        callback: (Result<Bitmap>) -> Unit
    ): CaptureHandle {
        val appContext = context.applicationContext
        val startedAtMs = SystemClock.elapsedRealtime()
        val completed = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val preparationGate = AtomicReference<CapturePreparationGate?>(null)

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
                    Log.d(PERF_TAG, "capture requested path=window windowId=$windowId")
                    service.captureWindow(windowId) { result ->
                        if (result.isSuccess) {
                            finish(result)
                        } else {
                            Log.w(
                                PERF_TAG,
                                "window capture failed; falling back to display: ${result.exceptionOrNull()?.message}"
                            )
                            captureDisplay(service, cancelled, ::finish)
                        }
                    }
                    return
                }
            }
            captureDisplay(service, cancelled, ::finish)
        }

        fun captureAfterPreparation(service: ScreenAskAccessibilityService) {
            prepareThenCapture(
                preparation = prepareCapture,
                cancelled = cancelled,
                gateReference = preparationGate,
                finish = ::finish
            ) {
                captureWithService(service)
            }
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
                        captureAfterPreparation(service)
                    }
                }
            }

            CaptureAvailability.CONNECTED -> {
                val service = ScreenAskAccessibilityService.active()
                if (service == null) {
                    finish(Result.failure(IllegalStateException("清晰截图服务正在重连，请稍后重试。")))
                } else {
                    captureAfterPreparation(service)
                }
            }
        }

        return CaptureHandle {
            cancelled.set(true)
            preparationGate.getAndSet(null)?.resolve(CapturePreparationOutcome.CANCELLED)
        }
    }

    private fun prepareThenCapture(
        preparation: CapturePreparation?,
        cancelled: AtomicBoolean,
        gateReference: AtomicReference<CapturePreparationGate?>,
        finish: (Result<Bitmap>) -> Unit,
        capture: () -> Unit
    ) {
        if (preparation == null) {
            capture()
            return
        }

        val gate = CapturePreparationGate()
        gateReference.set(gate)
        val timeout = Runnable {
            if (gate.resolve(CapturePreparationOutcome.TIMED_OUT) && !cancelled.get()) {
                gateReference.compareAndSet(gate, null)
                Log.w(PERF_TAG, "capture preparation timed out")
                finish(Result.failure(IllegalStateException("悬浮窗收起超时，请重试。")))
            }
        }
        mainHandler.post {
            if (cancelled.get()) {
                gate.resolve(CapturePreparationOutcome.CANCELLED)
                gateReference.compareAndSet(gate, null)
                return@post
            }
            Log.d(PERF_TAG, "capture preparation requested")
            mainHandler.postDelayed(timeout, CAPTURE_PREPARATION_TIMEOUT_MS)
            try {
                preparation.prepare {
                    mainHandler.post {
                        if (!gate.resolve(CapturePreparationOutcome.READY)) return@post
                        mainHandler.removeCallbacks(timeout)
                        gateReference.compareAndSet(gate, null)
                        if (cancelled.get()) return@post
                        Log.d(PERF_TAG, "capture preparation settled")
                        capture()
                    }
                }
            } catch (error: Exception) {
                if (gate.resolve(CapturePreparationOutcome.FAILED)) {
                    mainHandler.removeCallbacks(timeout)
                    gateReference.compareAndSet(gate, null)
                    finish(Result.failure(error))
                }
            }
        }
    }

    private fun captureDisplay(
        service: ScreenAskAccessibilityService,
        cancelled: AtomicBoolean,
        finish: (Result<Bitmap>) -> Unit
    ) {
        mainHandler.post {
            if (cancelled.get()) return@post
            try {
                Log.d(PERF_TAG, "capture requested path=display")
                service.captureDisplay(finish)
            } catch (error: Exception) {
                finish(Result.failure(error))
            }
        }
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val CAPTURE_PREPARATION_TIMEOUT_MS = 500L
}
