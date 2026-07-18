package com.screenask.assistant.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

/** System-bound service used for clear screen capture on Android 11 and later. */
class ScreenAskAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo?.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        activeService = this
        Log.d(PERF_TAG, "accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    fun findBestTargetWindowId(ownPackageName: String): Int? =
        findBestTargetWindow(ownPackageName)?.id

    @SuppressLint("NewApi")
    fun captureWindow(windowId: Int, callback: (Result<Bitmap>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            callback(Result.failure(IllegalStateException("当前 Android 版本不支持窗口级清晰截图。")))
            return
        }
        takeScreenshotOfWindow(
            windowId,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) = callback(screenshot.toBitmapResult())

                override fun onFailure(errorCode: Int) {
                    callback(Result.failure(IllegalStateException(describeScreenshotFailure(errorCode))))
                }
            }
        )
    }

    fun captureDisplay(callback: (Result<Bitmap>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(Result.failure(IllegalStateException("清晰截图需要 Android 11 或更高版本。")))
            return
        }
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) = callback(screenshot.toBitmapResult())

                override fun onFailure(errorCode: Int) {
                    callback(Result.failure(IllegalStateException(describeScreenshotFailure(errorCode))))
                }
            }
        )
    }

    private fun ScreenshotResult.toBitmapResult(): Result<Bitmap> {
        val buffer = hardwareBuffer
        val wrappedBitmap = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
        return try {
            if (wrappedBitmap == null) {
                Result.failure(IllegalStateException("清晰截图返回为空。"))
            } else {
                Result.success(wrappedBitmap.copy(Bitmap.Config.ARGB_8888, false))
            }
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            wrappedBitmap?.recycle()
            buffer.close()
        }
    }

    private fun findBestTargetWindow(ownPackageName: String): AccessibilityWindowInfo? {
        val normalizedOwnPackage = ownPackageName.lowercase(Locale.ROOT)
        val candidates = windows.orEmpty().filter { window ->
            window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                window.root?.packageName?.toString()?.lowercase(Locale.ROOT)
                    ?.let { it != normalizedOwnPackage }
                    ?: true
        }
        return candidates.firstOrNull { it.isFocused }
            ?: candidates.firstOrNull { it.isActive }
            ?: candidates.firstOrNull()
    }

    companion object {
        private const val PERF_TAG = "ScreenAskPerf"
        private const val CONNECTION_WAIT_TIMEOUT_MS = 2_000L
        private const val CONNECTION_POLL_INTERVAL_MS = 100L

        @Volatile
        private var activeService: ScreenAskAccessibilityService? = null

        fun active(): ScreenAskAccessibilityService? = activeService

        fun isConnected(): Boolean = activeService != null

        fun isEnabledInSettings(context: Context): Boolean {
            val enabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            ) == 1
            if (!enabled) return false
            val componentName = ComponentName(context, ScreenAskAccessibilityService::class.java)
                .flattenToString()
                .lowercase(Locale.ROOT)
            return Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty().split(':').any { it.lowercase(Locale.ROOT) == componentName }
        }

        fun availability(context: Context): CaptureAvailability = when {
            isConnected() -> CaptureAvailability.CONNECTED
            isEnabledInSettings(context) -> CaptureAvailability.ENABLED_CONNECTING
            else -> CaptureAvailability.DISABLED
        }

        fun isEnabledOrConnecting(context: Context): Boolean =
            availability(context) != CaptureAvailability.DISABLED

        /** Waits for the system to bind an already user-enabled service after process recreation. */
        fun awaitConnection(
            context: Context,
            timeoutMs: Long = CONNECTION_WAIT_TIMEOUT_MS,
            callback: (ScreenAskAccessibilityService?) -> Unit
        ) {
            val appContext = context.applicationContext
            active()?.let(callback)
                ?: if (!isEnabledInSettings(appContext)) {
                    callback(null)
                } else {
                    val deadlineMs = SystemClock.elapsedRealtime() + timeoutMs
                    val handler = Handler(Looper.getMainLooper())
                    val poll = object : Runnable {
                        override fun run() {
                            active()?.let {
                                callback(it)
                                return
                            }
                            if (!isEnabledInSettings(appContext) || SystemClock.elapsedRealtime() >= deadlineMs) {
                                callback(null)
                            } else {
                                handler.postDelayed(this, CONNECTION_POLL_INTERVAL_MS)
                            }
                        }
                    }
                    handler.post(poll)
                }
        }

        fun describeScreenshotFailure(errorCode: Int): String = when (errorCode) {
            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "截图请求过于频繁，请稍等一秒后再试。"
            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "清晰截图服务尚未开启。"
            ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> "当前窗口暂时无法截图，请切回目标页面后重试。"
            ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "当前页面禁止截图或包含受保护内容。"
            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "当前显示器无法截图，请在手机主屏幕上重试。"
            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "系统截图服务暂时失败，请稍后重试。"
            else -> "清晰截图失败，错误码：$errorCode。"
        }
    }
}

enum class CaptureAvailability {
    CONNECTED,
    ENABLED_CONNECTING,
    DISABLED
}
