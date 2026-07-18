package com.screenask.assistant.capture

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.screenask.assistant.ai.AssistOperation
import java.util.Locale

class ScreenAskAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo?.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        activeService = this
        Log.d(PERF_TAG, "accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (activeService === this) {
            activeService = null
        }
        super.onDestroy()
    }

    fun findBestTargetWindowId(ownPackageName: String): Int? {
        return findBestTargetWindow(ownPackageName)?.id
    }

    fun findBestTargetPackageName(ownPackageName: String): String? {
        return findBestTargetWindow(ownPackageName)?.packageNameOrNull()
    }

    fun extractBestWindowText(
        ownPackageName: String,
        operation: AssistOperation,
        userPrompt: String
    ): Result<AccessibleScreenText> {
        return runCatching {
            val window = findBestTargetWindow(ownPackageName)
                ?: throw IllegalStateException("未找到可读取的目标窗口。")
            val root = window.root ?: rootInActiveWindow
                ?: throw IllegalStateException("当前页面未提供可访问文字。")
            val nodes = mutableListOf<AccessibleTextNode>()
            val pending = ArrayDeque<AccessibilityNodeInfo>()
            pending.add(root)
            var inspected = 0
            while (pending.isNotEmpty() && inspected < MAX_TEXT_NODES) {
                val node = pending.removeFirst()
                inspected += 1
                if (node.isVisibleToUser && node.isImportantForAccessibility && !node.isPassword) {
                    val value = sequenceOf(node.text, node.contentDescription)
                        .mapNotNull { it?.toString()?.trim() }
                        .firstOrNull { it.isNotBlank() }
                    if (!value.isNullOrBlank()) {
                        val bounds = Rect()
                        node.getBoundsInScreen(bounds)
                        if (!bounds.isEmpty) {
                            nodes += AccessibleTextNode(value, bounds)
                        }
                    }
                }
                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let(pending::addLast)
                }
            }
            val normalized = AccessibleTextQuality.normalize(nodes)
            if (!AccessibleTextQuality.isUsable(normalized, nodes.size, operation, userPrompt)) {
                throw IllegalStateException("当前页面的无障碍文字不足以可靠分析。")
            }
            AccessibleScreenText(
                packageName = root.packageName?.toString(),
                windowId = window.id,
                text = normalized,
                nodes = nodes.size
            )
        }
    }

    private fun findBestTargetWindow(ownPackageName: String): AccessibilityWindowInfo? {
        val normalizedOwnPackage = ownPackageName.lowercase(Locale.ROOT)
        val candidates = windows.orEmpty()
            .filter { window ->
                window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    window.packageNameOrNull()
                        ?.lowercase(Locale.ROOT)
                        ?.let { it != normalizedOwnPackage }
                        ?: true
            }

        return candidates.firstOrNull { it.isFocused }
            ?: candidates.firstOrNull { it.isActive }
            ?: candidates.firstOrNull()
    }

    @SuppressLint("NewApi")
    fun captureWindow(windowId: Int, callback: (Result<Bitmap>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            callback(Result.failure(IllegalStateException("当前 Android 版本不支持窗口级无障碍截图。")))
            return
        }

        takeScreenshotOfWindow(
            windowId,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    callback(screenshot.toBitmapResult())
                }

                override fun onFailure(errorCode: Int) {
                    callback(Result.failure(IllegalStateException(describeScreenshotFailure(errorCode))))
                }
            }
        )
    }

    fun captureDisplay(callback: (Result<Bitmap>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(Result.failure(IllegalStateException("当前 Android 版本不支持无障碍截图，请使用 Android 11 或更高版本。")))
            return
        }

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    callback(screenshot.toBitmapResult())
                }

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
                Result.failure(IllegalStateException("无障碍截图返回为空。"))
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

    private fun AccessibilityWindowInfo.packageNameOrNull(): String? {
        return runCatching { root?.packageName?.toString() }.getOrNull()
    }

    companion object {
        private const val PERF_TAG = "ScreenAskPerf"
        private const val MAX_TEXT_NODES = 500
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
            if (!enabled) {
                return false
            }

            val componentName = ComponentName(context, ScreenAskAccessibilityService::class.java)
                .flattenToString()
                .lowercase(Locale.ROOT)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabledServices
                .split(':')
                .any { it.lowercase(Locale.ROOT) == componentName }
        }

        fun availability(context: Context): CaptureAvailability {
            return when {
                isConnected() -> CaptureAvailability.CONNECTED
                isEnabledInSettings(context) -> CaptureAvailability.ENABLED_CONNECTING
                else -> CaptureAvailability.DISABLED
            }
        }

        fun isReady(context: Context): Boolean = availability(context) == CaptureAvailability.CONNECTED

        fun isEnabledOrConnecting(context: Context): Boolean =
            availability(context) != CaptureAvailability.DISABLED

        /** Wait briefly for the system-managed service binding after process recreation. */
        fun awaitConnection(
            context: Context,
            timeoutMs: Long = CONNECTION_WAIT_TIMEOUT_MS,
            callback: (ScreenAskAccessibilityService?) -> Unit
        ) {
            val appContext = context.applicationContext
            val connected = active()
            if (connected != null) {
                callback(connected)
                return
            }
            if (!isEnabledInSettings(appContext)) {
                callback(null)
                return
            }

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
                        return
                    }
                    handler.postDelayed(this, CONNECTION_POLL_INTERVAL_MS)
                }
            }
            handler.post(poll)
        }

        fun describeScreenshotFailure(errorCode: Int): String {
            return when (errorCode) {
                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                    "截图请求过于频繁，请稍等一秒后再试。"

                ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                    "无障碍截图服务尚未开启，请在系统无障碍设置中开启“屏问”。"

                ERROR_TAKE_SCREENSHOT_INVALID_WINDOW ->
                    "当前窗口暂时无法截图，请切回目标页面后重试。"

                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                    "当前页面禁止截图或包含受保护内容，系统无法返回清晰画面。"

                ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY ->
                    "当前显示器无法截图，请在手机主屏幕上重试。"

                ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR ->
                    "系统截图服务暂时失败，请稍后重试。"

                else ->
                    "无障碍截图失败，错误码：$errorCode。"
            }
        }
    }
}

enum class CaptureAvailability {
    CONNECTED,
    ENABLED_CONNECTING,
    DISABLED
}
