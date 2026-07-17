package com.screenask.assistant.overlay

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.data.LastOcrStore
import com.screenask.assistant.network.AssistRequest
import com.screenask.assistant.network.AssistResult
import com.screenask.assistant.network.AssistCallHandle
import com.screenask.assistant.network.AssistStreamCallbacks
import com.screenask.assistant.network.BitmapDataUrlEncoder
import com.screenask.assistant.network.ModelCapabilityResolver
import com.screenask.assistant.network.ScreenAskApiClient
import com.screenask.assistant.ocr.LowQualityImageException
import com.screenask.assistant.ocr.MlKitOcrEngine
import com.screenask.assistant.ocr.OcrResult
import java.util.concurrent.Executors

object OverlayAssistCoordinator {
    interface UiCallbacks {
        fun onState(state: AssistUiState)
        fun onOcrStarted()
        fun onFinished()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val imageExecutor = Executors.newSingleThreadExecutor()
    private val ocrEngine = MlKitOcrEngine()
    private val lock = Any()

    @Volatile
    private var uiCallbacks: UiCallbacks? = null

    @Volatile
    private var latestState: AssistUiState = AssistUiState.Idle

    private var activeRequestToken = 0
    private var activeRequestStartedAtMs = 0L
    private var finishPending = false
    private var activeAssistCall: AssistCallHandle? = null

    fun attachUi(callbacks: UiCallbacks) {
        uiCallbacks = callbacks
        mainHandler.post {
            if (uiCallbacks !== callbacks) {
                return@post
            }
            callbacks.onState(latestState)
            if (consumeFinishPending()) {
                callbacks.onFinished()
            }
        }
    }

    fun detachUi(callbacks: UiCallbacks) {
        if (uiCallbacks === callbacks) {
            uiCallbacks = null
        }
    }

    fun startCaptureFlow(
        context: Context,
        operation: AssistOperation,
        userPrompt: String,
        beforeFullScreenCapture: (() -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        cancelCurrentAssistCall()
        val requestToken = synchronized(lock) {
            activeRequestToken += 1
            activeRequestStartedAtMs = SystemClock.elapsedRealtime()
            finishPending = false
            activeRequestToken
        }

        updateState(AssistUiState.Capturing())
        logPerf(requestToken, "capture flow started operation=$operation")
        ScreenCaptureGateway.capture(
            context = appContext,
            beforeFullScreenCapture = beforeFullScreenCapture
        ) { captureResult ->
            if (!isRequestCurrent(requestToken)) {
                captureResult.getOrNull()?.recycle()
                return@capture
            }
            handleCapturedBitmap(appContext, requestToken, operation, userPrompt, captureResult)
        }
    }

    fun cancelActiveRequest() {
        cancelCurrentAssistCall()
        synchronized(lock) {
            activeRequestToken += 1
            activeRequestStartedAtMs = 0L
            finishPending = false
        }
    }

    fun resetUiState() {
        synchronized(lock) {
            finishPending = false
        }
        latestState = AssistUiState.Idle
    }

    private fun handleCapturedBitmap(
        context: Context,
        requestToken: Int,
        operation: AssistOperation,
        userPrompt: String,
        result: Result<Bitmap>
    ) {
        val bitmap = result.getOrElse { error ->
            reportError(context, requestToken, "Screenshot failed: ${error.message}")
            return
        }

        if (!isRequestCurrent(requestToken)) {
            bitmap.recycle()
            return
        }

        logPerf(
            requestToken,
            "capture delivered size=${bitmap.width}x${bitmap.height}"
        )
        val preferences = AppPreferences(context)
        val modelAcceptsScreenshot = ModelCapabilityResolver.acceptsImages(
            preferences.getProviderModel(),
            preferences.getModelInputMode()
        )
        if (modelAcceptsScreenshot) {
            submitVisualAssist(context, requestToken, operation, userPrompt, bitmap)
            return
        }

        notifyOcrStarted()
        updateState(AssistUiState.Recognizing())
        val ocrStartedAtMs = SystemClock.elapsedRealtime()
        logPerf(requestToken, "ocr started")
        val debugCapturePath: String? = null
        ocrEngine.recognize(bitmap, ocr@{ ocrResult ->
            bitmap.recycle()
            if (!isRequestCurrent(requestToken)) {
                return@ocr
            }

            logPerf(
                requestToken,
                "ocr callback received in ${SystemClock.elapsedRealtime() - ocrStartedAtMs}ms " +
                    "success=${ocrResult.isSuccess}"
            )

            executor.execute {
                if (!isRequestCurrent(requestToken)) {
                    return@execute
                }

                val recognized = ocrResult.getOrElse { error ->
                    if (error is LowQualityImageException) {
                        reportError(context, requestToken, "OCR failed: ${error.message}")
                        return@execute
                    }
                    OcrResult(rawText = "", scene = "image_only")
                }

                if (!isRequestCurrent(requestToken)) {
                    return@execute
                }

                logPerf(
                    requestToken,
                    "ocr accepted source=${recognized.source} rawTextLength=${recognized.rawText.length}"
                )
                LastOcrStore.result = recognized
                updateState(AssistUiState.Streaming("正在请求模型回答..."))
                submitAssistInternal(
                    context = context,
                    requestToken = requestToken,
                    operation = operation,
                    userPrompt = userPrompt,
                    rawText = recognized.rawText,
                    scene = recognized.scene,
                    screenshotDataUrl = null,
                    debugCapturePath = debugCapturePath
                )
            }
        })
    }

    private fun submitVisualAssist(
        context: Context,
        requestToken: Int,
        operation: AssistOperation,
        userPrompt: String,
        bitmap: Bitmap
    ) {
        updateState(AssistUiState.Capturing("正在发送高清截图给模型..."))
        val encodeStartedAtMs = SystemClock.elapsedRealtime()
        imageExecutor.execute {
            val screenshotDataUrl = runCatching {
                BitmapDataUrlEncoder.toScreenshotDataUrl(bitmap)
            }.onSuccess {
                logPerf(
                    requestToken,
                    "image encoded in ${SystemClock.elapsedRealtime() - encodeStartedAtMs}ms"
                )
            }.onFailure { error ->
                Log.w(
                    PERF_TAG,
                    "request#$requestToken image encode failed after " +
                        "${SystemClock.elapsedRealtime() - encodeStartedAtMs}ms",
                    error
                )
            }.getOrNull()
            bitmap.recycle()

            if (!isRequestCurrent(requestToken)) {
                return@execute
            }

            if (screenshotDataUrl.isNullOrBlank()) {
                reportError(context, requestToken, "Screenshot encoding failed.")
                return@execute
            }

            updateState(AssistUiState.Streaming("正在请求模型回答..."))
            submitAssistInternal(
                context = context,
                requestToken = requestToken,
                operation = operation,
                userPrompt = userPrompt,
                rawText = "",
                scene = "image_only",
                screenshotDataUrl = screenshotDataUrl,
                debugCapturePath = null
            )
        }
    }

    private fun submitAssist(
        context: Context,
        requestToken: Int,
        operation: AssistOperation,
        userPrompt: String,
        rawText: String,
        scene: String,
        screenshotDataUrl: String?,
        debugCapturePath: String?
    ) {
        updateState(AssistUiState.Streaming("正在请求模型回答..."))
        executor.execute {
            submitAssistInternal(
                context = context,
                requestToken = requestToken,
                operation = operation,
                userPrompt = userPrompt,
                rawText = rawText,
                scene = scene,
                screenshotDataUrl = screenshotDataUrl,
                debugCapturePath = debugCapturePath
            )
        }
    }

    private fun submitAssistInternal(
        context: Context,
        requestToken: Int,
        operation: AssistOperation,
        userPrompt: String,
        rawText: String,
        scene: String,
        screenshotDataUrl: String?,
        debugCapturePath: String?
    ) {
        if (!isRequestCurrent(requestToken)) {
            return
        }

        val apiClient = ScreenAskApiClient(AppPreferences(context))
        synchronized(lock) {
            if (activeRequestToken != requestToken) {
                return
            }
            activeAssistCall?.cancel()
            activeAssistCall = apiClient
        }

        try {
            logPerf(
                requestToken,
                "request body ready rawTextLength=${rawText.length} hasImage=${!screenshotDataUrl.isNullOrBlank()}"
            )
            val request = AssistRequest(
                operation = operation,
                rawText = rawText,
                scene = scene,
                userPrompt = userPrompt,
                screenshotDataUrl = screenshotDataUrl
            )
            val streamedContent = StringBuilder()
            var lastUiUpdateAtMs = 0L
            var firstTokenSeen = false
            logPerf(requestToken, "model request started")
            val result = apiClient.assistStreaming(
                request,
                object : AssistStreamCallbacks {
                    override fun onThinkingStarted() {
                        if (!isRequestCurrent(requestToken)) return
                        updateState(AssistUiState.Thinking())
                        logPerf(requestToken, "first provider reasoning event")
                    }

                    override fun onFirstToken() {
                        if (!isRequestCurrent(requestToken)) {
                            return
                        }
                        firstTokenSeen = true
                        updateState(AssistUiState.Streaming("正在接收模型回答..."))
                        logPerf(requestToken, "first delta")
                    }

                    override fun onDelta(delta: String) {
                        if (!isRequestCurrent(requestToken)) {
                            return
                        }
                        streamedContent.append(delta)
                        val now = SystemClock.elapsedRealtime()
                        if (
                            firstTokenSeen &&
                            (now - lastUiUpdateAtMs >= STREAM_UI_UPDATE_INTERVAL_MS ||
                                streamedContent.length <= delta.length)
                        ) {
                            lastUiUpdateAtMs = now
                            OverlayService.showStreamingResult(
                                context,
                                "正在生成回答",
                                withDebugCapturePath(streamedContent.toString(), debugCapturePath)
                            )
                        }
                    }

                    override fun onComplete(content: String) {
                        if (!isRequestCurrent(requestToken)) {
                            return
                        }
                        logPerf(requestToken, "final result text completed length=${content.length}")
                    }
                }
            )

            if (!isRequestCurrent(requestToken)) {
                return
            }

            logPerf(requestToken, "model response received")
            mainHandler.post {
                if (!isRequestCurrent(requestToken)) {
                    return@post
                }
                OverlayService.showResult(
                    context,
                    result.title,
                    result.summary,
                    formatResultContent(result, debugCapturePath)
                )
                logPerf(requestToken, "result shown")
                notifyFinished(requestToken)
            }
        } catch (error: Exception) {
            reportModelRequestFailure(
                context = context,
                requestToken = requestToken,
                error = error,
                rawText = rawText,
                hasScreenshot = !screenshotDataUrl.isNullOrBlank(),
                debugCapturePath = debugCapturePath
            )
        } finally {
            synchronized(lock) {
                if (activeAssistCall === apiClient) {
                    activeAssistCall = null
                }
            }
        }
    }

    private fun cancelCurrentAssistCall() {
        val call = synchronized(lock) {
            activeAssistCall.also { activeAssistCall = null }
        }
        call?.cancel()
    }

    private fun reportModelRequestFailure(
        context: Context,
        requestToken: Int,
        error: Exception,
        rawText: String,
        hasScreenshot: Boolean,
        debugCapturePath: String?
    ) {
        mainHandler.post {
            if (!isRequestCurrent(requestToken)) {
                return@post
            }
            val content = buildString {
                appendLine("模型请求失败，未收到 AI 回复。")
                appendLine()
                appendLine(error.message ?: error.javaClass.simpleName)
                appendLine()
                if (rawText.isNotBlank()) {
                    appendLine("本次已识别到的屏幕文字：")
                    append(rawText.take(MAX_FAILURE_OCR_PREVIEW_LENGTH))
                    if (rawText.length > MAX_FAILURE_OCR_PREVIEW_LENGTH) {
                        appendLine()
                        append("...（内容过长，已截断）")
                    }
                } else if (hasScreenshot) {
                    append("截图已获取，但没有识别到文字；模型服务当前不可用，因此无法继续基于图片回答。")
                } else {
                    append("截图和文字识别结果都不可用，请重新尝试。")
                }
            }
            OverlayService.showResult(
                context,
                "模型请求失败",
                "请检查模型网络、base URL、API Key 或模型名。",
                withDebugCapturePath(content, debugCapturePath)
            )
            notifyFinished(requestToken)
        }
    }

    private fun reportError(context: Context, requestToken: Int, message: String) {
        mainHandler.post {
            if (!isRequestCurrent(requestToken)) {
                return@post
            }
            OverlayService.showError(context, message)
            notifyFinished(requestToken)
        }
    }

    private fun notifyFinished(requestToken: Int) {
        if (!isRequestCurrent(requestToken)) {
            return
        }

        synchronized(lock) {
            if (activeRequestToken == requestToken) {
                finishPending = true
            }
        }

        mainHandler.post {
            val callbacks = uiCallbacks ?: return@post
            if (consumeFinishPending()) {
                callbacks.onFinished()
            }
        }
    }

    private fun updateState(state: AssistUiState) {
        latestState = state
        mainHandler.post {
            uiCallbacks?.onState(state)
        }
    }

    private fun notifyOcrStarted() {
        mainHandler.post {
            uiCallbacks?.onOcrStarted()
        }
    }

    private fun isRequestCurrent(requestToken: Int): Boolean {
        synchronized(lock) {
            return activeRequestToken == requestToken
        }
    }

    private fun Bitmap.safeCopy(): Bitmap {
        return copy(config ?: Bitmap.Config.ARGB_8888, false)
    }

    private fun logPerf(requestToken: Int, stage: String) {
        val elapsedMs = synchronized(lock) {
            if (activeRequestToken != requestToken || activeRequestStartedAtMs == 0L) {
                null
            } else {
                SystemClock.elapsedRealtime() - activeRequestStartedAtMs
            }
        }
        if (elapsedMs == null) {
            Log.d(PERF_TAG, "request#$requestToken $stage")
            return
        }
        Log.d(PERF_TAG, "request#$requestToken $stage total=${elapsedMs}ms")
    }

    private fun consumeFinishPending(): Boolean {
        synchronized(lock) {
            if (!finishPending) {
                return false
            }
            finishPending = false
            return true
        }
    }

    private fun formatResultContent(result: AssistResult): String {
        return formatResultContent(result, debugCapturePath = null)
    }

    private fun formatResultContent(result: AssistResult, debugCapturePath: String?): String {
        if (debugCapturePath.isNullOrBlank()) {
            return result.content
        }
        return buildString {
            append(result.content)
            append("\n\n[debug_capture]\n")
            append(debugCapturePath)
        }
    }

    private fun withDebugCapturePath(message: String, debugCapturePath: String?): String {
        if (debugCapturePath.isNullOrBlank()) {
            return message
        }
        return "$message\n\n[debug_capture]\n$debugCapturePath"
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val MAX_FAILURE_OCR_PREVIEW_LENGTH = 4000
    private const val STREAM_UI_UPDATE_INTERVAL_MS = 90L
}
