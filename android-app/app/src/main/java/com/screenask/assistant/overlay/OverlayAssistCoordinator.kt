package com.screenask.assistant.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.capture.ScreenAskAccessibilityService
import com.screenask.assistant.capture.ScreenCaptureGateway
import com.screenask.assistant.data.AppPreferences
import com.screenask.assistant.data.LastOcrStore
import com.screenask.assistant.network.AssistCallHandle
import com.screenask.assistant.network.AssistRequest
import com.screenask.assistant.network.AssistResult
import com.screenask.assistant.network.BitmapDataUrlEncoder
import com.screenask.assistant.network.ModelCapabilityResolver
import com.screenask.assistant.network.ScreenAskApiClient
import com.screenask.assistant.network.AssistStreamCallbacks
import com.screenask.assistant.ocr.LowQualityImageException
import com.screenask.assistant.ocr.MlKitOcrEngine
import com.screenask.assistant.ocr.OcrCancelledException
import com.screenask.assistant.ocr.OcrResult
import com.screenask.assistant.settings.ModelInputMode
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object OverlayAssistCoordinator {
    interface UiCallbacks {
        fun onState(state: AssistUiState)
        fun onOcrStarted()
        fun onFinished()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        LinkedBlockingQueue()
    )
    private val imageExecutor = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        LinkedBlockingQueue()
    )
    private val ocrEngine = MlKitOcrEngine()
    private val lock = Any()

    @Volatile
    private var uiCallbacks: UiCallbacks? = null

    @Volatile
    private var latestState: AssistUiState = AssistUiState.Idle

    private var activeRequestToken = 0
    private var activeRequestStartedAtMs = 0L
    private var finishPending = false
    private var activeJob: AssistJob? = null

    fun attachUi(callbacks: UiCallbacks) {
        uiCallbacks = callbacks
        mainHandler.post {
            if (uiCallbacks !== callbacks) return@post
            callbacks.onState(latestState)
            if (consumeFinishPending()) callbacks.onFinished()
        }
    }

    fun detachUi(callbacks: UiCallbacks) {
        if (uiCallbacks === callbacks) uiCallbacks = null
    }

    fun startCaptureFlow(
        context: Context,
        operation: AssistOperation,
        userPrompt: String,
        beforeFullScreenCapture: (() -> Unit)? = null,
        captureScope: CaptureScope = CaptureScope.FULL_SCREEN
    ) {
        val appContext = context.applicationContext
        val job = beginJob()
        updateState(AssistUiState.Capturing())
        logPerf(job, "capture flow started operation=$operation")

        val preferences = AppPreferences(appContext)
        val targetPackageName = ScreenAskAccessibilityService.active()
            ?.findBestTargetPackageName(appContext.packageName)
        if (preferences.isPackageBlocked(targetPackageName)) {
            reportError(context, job, "已阻止从敏感应用读取或发送屏幕内容：$targetPackageName")
            return
        }
        if (
            captureScope == CaptureScope.FULL_SCREEN &&
            preferences.getModelInputModeForOperation(operation) == ModelInputMode.SMART_FAST
        ) {
            val fastStartedAtMs = SystemClock.elapsedRealtime()
            val textResult = ScreenAskAccessibilityService.active()
                ?.extractBestWindowText(appContext.packageName, operation, userPrompt)
            if (textResult?.isSuccess == true && isCurrent(job)) {
                val accessible = textResult.getOrThrow()
                logPerf(
                    job,
                    "smart fast accepted nodes=${accessible.nodes} textLength=${accessible.text.length} " +
                        "in ${SystemClock.elapsedRealtime() - fastStartedAtMs}ms"
                )
                submitContext(
                    appContext,
                    job,
                    operation,
                    userPrompt,
                    ScreenContext(
                        rawText = accessible.text,
                        scene = "accessible_text",
                        source = ScreenContext.Source.ACCESSIBILITY_TEXT,
                        packageName = accessible.packageName
                    )
                )
                return
            }
            logPerf(
                job,
                "smart fast fallback reason=${textResult?.exceptionOrNull()?.message ?: "service unavailable"}"
            )
        }

        ScreenCaptureGateway.capture(
            context = appContext,
            beforeFullScreenCapture = beforeFullScreenCapture
        ) { captureResult ->
            if (!isCurrent(job)) {
                captureResult.getOrNull()?.recycle()
                return@capture
            }
            val bitmap = captureResult.getOrNull()
            if (captureScope == CaptureScope.REGION && bitmap != null) {
                updateState(AssistUiState.SelectingRegion())
                RegionSelectionOverlay.show(appContext, bitmap) { selected ->
                    if (!isCurrent(job)) {
                        selected.getOrNull()?.recycle()
                        return@show
                    }
                    handleCapturedBitmap(appContext, job, operation, userPrompt, selected)
                }
            } else {
                handleCapturedBitmap(appContext, job, operation, userPrompt, captureResult)
            }
        }
    }

    fun startTextFlow(
        context: Context,
        operation: AssistOperation,
        userPrompt: String,
        selectedText: String
    ) {
        val appContext = context.applicationContext
        val text = selectedText.trim()
        val job = beginJob()
        if (text.isBlank()) {
            reportError(appContext, job, "没有收到可分析的文本。")
            return
        }
        updateState(AssistUiState.Streaming("正在分析选中的文本..."))
        logPerf(job, "selected text flow started operation=$operation textLength=${text.length}")
        submitContext(
            context = appContext,
            job = job,
            operation = operation,
            userPrompt = userPrompt,
            screenContext = ScreenContext(
                rawText = text,
                scene = "selected_text",
                source = ScreenContext.Source.ACCESSIBILITY_TEXT
            )
        )
    }

    /** Reads a user-shared image in memory, then follows the normal vision-or-OCR route. */
    fun startImageFlow(
        context: Context,
        operation: AssistOperation,
        userPrompt: String,
        imageUri: Uri
    ) {
        val appContext = context.applicationContext
        val job = beginJob()
        updateState(AssistUiState.Capturing("正在读取共享图片..."))
        logPerf(job, "shared image flow started operation=$operation")
        job.imageFuture = imageExecutor.submit {
            val result = runCatching { decodeSharedImage(appContext, imageUri) }
            val bitmap = result.getOrNull()
            if (!isCurrent(job)) {
                bitmap?.recycle()
                return@submit
            }
            handleCapturedBitmap(
                context = appContext,
                job = job,
                operation = operation,
                userPrompt = userPrompt,
                result = result,
                visualSource = ScreenContext.Source.SHARED_IMAGE
            )
        }
    }

    fun startFollowUpFlow(context: Context, userPrompt: String) {
        val appContext = context.applicationContext
        val session = AssistSessionStore.current()
        if (session == null) {
            val job = beginJob()
            reportError(appContext, job, "当前屏幕上下文已失效，请先重新截取画面。")
            return
        }
        val job = beginJob()
        updateState(AssistUiState.Streaming("正在沿用当前屏幕继续提问..."))
        logPerf(job, "follow up started session=${session.id}")
        submitContext(
            context = appContext,
            job = job,
            operation = AssistOperation.ASK,
            userPrompt = userPrompt,
            screenContext = session.context,
            session = session
        )
    }

    fun hasReusableSession(): Boolean = AssistSessionStore.hasActiveSession()

    fun clearSession() {
        AssistSessionStore.clear()
    }

    fun cancelActiveRequest() {
        val cancelled = synchronized(lock) {
            activeRequestToken += 1
            activeRequestStartedAtMs = 0L
            finishPending = false
            activeJob.also { activeJob = null }
        }
        cancelled?.cancel()
        workerExecutor.queue.clear()
        imageExecutor.queue.clear()
        latestState = AssistUiState.Idle
    }

    fun resetUiState() {
        synchronized(lock) { finishPending = false }
        latestState = AssistUiState.Idle
    }

    private fun beginJob(): AssistJob {
        val previous = synchronized(lock) {
            activeJob.also { activeJob = null }
        }
        previous?.cancel()
        workerExecutor.queue.clear()
        imageExecutor.queue.clear()
        return synchronized(lock) {
            activeRequestToken += 1
            activeRequestStartedAtMs = SystemClock.elapsedRealtime()
            finishPending = false
            AssistJob(activeRequestToken).also { activeJob = it }
        }
    }

    private fun handleCapturedBitmap(
        context: Context,
        job: AssistJob,
        operation: AssistOperation,
        userPrompt: String,
        result: Result<Bitmap>,
        visualSource: ScreenContext.Source = ScreenContext.Source.VISION
    ) {
        val bitmap = result.getOrElse { error ->
            if (error is RegionSelectionCancelledException) {
                updateState(AssistUiState.Cancelled("已取消区域选择"))
                notifyFinished(job)
                return
            }
            reportError(context, job, "截图失败：${error.message}")
            return
        }
        if (!isCurrent(job)) {
            bitmap.recycle()
            return
        }

        logPerf(job, "capture delivered size=${bitmap.width}x${bitmap.height}")
        val preferences = AppPreferences(context)
        val modelAcceptsScreenshot = ModelCapabilityResolver.acceptsImages(
            preferences.getProviderModelForOperation(operation),
            preferences.getModelInputModeForOperation(operation)
        )
        if (modelAcceptsScreenshot) {
            submitVisualAssist(context, job, operation, userPrompt, bitmap, visualSource)
            return
        }

        notifyOcrStarted()
        updateState(AssistUiState.Recognizing())
        val ocrStartedAtMs = SystemClock.elapsedRealtime()
        logPerf(job, "ocr started")
        ocrEngine.recognize(bitmap, { !isCurrent(job) }) { ocrResult ->
            bitmap.recycle()
            if (!isCurrent(job)) return@recognize

            logPerf(
                job,
                "ocr callback received in ${SystemClock.elapsedRealtime() - ocrStartedAtMs}ms success=${ocrResult.isSuccess}"
            )
            val recognized = ocrResult.getOrElse { error ->
                if (error is OcrCancelledException) return@recognize
                if (error is LowQualityImageException) {
                    reportError(context, job, "文字识别失败：${error.message}")
                    return@recognize
                }
                OcrResult(rawText = "", scene = "image_only")
            }
            if (!isCurrent(job)) return@recognize
            LastOcrStore.result = recognized
            logPerf(job, "ocr accepted source=${recognized.source} rawTextLength=${recognized.rawText.length}")
            submitContext(
                context,
                job,
                operation,
                userPrompt,
                ScreenContext(
                    rawText = recognized.rawText,
                    scene = recognized.scene,
                    source = ScreenContext.Source.OCR
                )
            )
        }
    }

    private fun submitVisualAssist(
        context: Context,
        job: AssistJob,
        operation: AssistOperation,
        userPrompt: String,
        bitmap: Bitmap,
        source: ScreenContext.Source
    ) {
        updateState(AssistUiState.Capturing("正在发送高清截图给模型..."))
        val encodeStartedAtMs = SystemClock.elapsedRealtime()
        job.imageFuture = imageExecutor.submit {
            val dataUrl = runCatching { BitmapDataUrlEncoder.toScreenshotDataUrl(bitmap) }
                .onSuccess {
                    logPerf(job, "image encoded in ${SystemClock.elapsedRealtime() - encodeStartedAtMs}ms")
                }
                .getOrElse { error ->
                    Log.w(PERF_TAG, "request#${job.token} image encode failed", error)
                    ""
                }
            bitmap.recycle()
            if (!isCurrent(job)) return@submit
            if (dataUrl.isBlank()) {
                reportError(context, job, "截图编码失败。")
                return@submit
            }
            submitContext(
                context,
                job,
                operation,
                userPrompt,
                ScreenContext(
                    rawText = "",
                    scene = "image_only",
                    screenshotDataUrl = dataUrl,
                    source = source
                )
            )
        }
    }

    private fun decodeSharedImage(context: Context, imageUri: Uri): Bitmap {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(imageUri).orEmpty()
        require(mimeType.isBlank() || mimeType.startsWith("image/", ignoreCase = true)) {
            "共享内容不是图片。"
        }
        resolver.openAssetFileDescriptor(imageUri, "r")?.use { descriptor ->
            if (descriptor.length > MAX_SHARED_IMAGE_BYTES) {
                throw IllegalArgumentException("共享图片过大，请选择小于 15 MB 的图片。")
            }
        }
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, imageUri)) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val longest = maxOf(width, height)
            if (longest > MAX_SHARED_IMAGE_EDGE) {
                val scale = MAX_SHARED_IMAGE_EDGE.toFloat() / longest
                decoder.setTargetSize(
                    (width * scale).toInt().coerceAtLeast(1),
                    (height * scale).toInt().coerceAtLeast(1)
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }

    private fun submitContext(
        context: Context,
        job: AssistJob,
        operation: AssistOperation,
        userPrompt: String,
        screenContext: ScreenContext,
        session: AssistSession? = null
    ) {
        if (!isCurrent(job)) return
        val activeSession = session ?: AssistSessionStore.begin(screenContext)
        OverlayService.showSource(
            context,
            when (screenContext.source) {
                ScreenContext.Source.ACCESSIBILITY_TEXT -> screenContext.packageName
                    ?.let { packageName -> "来源：页面文字（$packageName）" }
                    ?: "来源：页面文字"
                ScreenContext.Source.OCR -> "来源：屏幕文字识别"
                ScreenContext.Source.VISION -> "来源：高清屏幕截图"
                ScreenContext.Source.SHARED_IMAGE -> "来源：共享图片"
            }
        )
        updateState(AssistUiState.Streaming("正在请求模型回答..."))
        job.workerFuture = workerExecutor.submit {
            submitAssistInternal(context, job, operation, userPrompt, activeSession)
        }
    }

    private fun submitAssistInternal(
        context: Context,
        job: AssistJob,
        operation: AssistOperation,
        userPrompt: String,
        session: AssistSession
    ) {
        if (!isCurrent(job)) return
        val preferences = AppPreferences(context)
        val apiClient = ScreenAskApiClient(preferences)
        synchronized(lock) {
            if (!isCurrent(job)) return
            job.call = apiClient
        }

        val screenContext = session.context
        try {
            val request = AssistRequest(
                operation = operation,
                rawText = screenContext.rawText,
                scene = screenContext.scene,
                userPrompt = userPrompt,
                screenshotDataUrl = screenContext.screenshotDataUrl,
                conversation = session.turns.toList(),
                translationTarget = preferences.getTranslationTargetLanguage()
            )
            logPerf(
                job,
                "request body ready source=${screenContext.source} rawTextLength=${screenContext.rawText.length} " +
                    "hasImage=${!screenContext.screenshotDataUrl.isNullOrBlank()} history=${session.turns.size}"
            )
            val streamedContent = StringBuilder()
            var lastUiUpdateAtMs = 0L
            var firstTokenSeen = false
            logPerf(job, "model request started")
            val result = apiClient.assistStreaming(
                request,
                object : AssistStreamCallbacks {
                    override fun onThinkingStarted() {
                        if (!isCurrent(job)) return
                        updateState(AssistUiState.Thinking())
                        logPerf(job, "first provider reasoning event")
                    }

                    override fun onFirstToken() {
                        if (!isCurrent(job)) return
                        firstTokenSeen = true
                        updateState(AssistUiState.Streaming("正在接收模型回答..."))
                        logPerf(job, "first delta")
                    }

                    override fun onDelta(delta: String) {
                        if (!isCurrent(job)) return
                        streamedContent.append(delta)
                        val now = SystemClock.elapsedRealtime()
                        if (firstTokenSeen && (now - lastUiUpdateAtMs >= STREAM_UI_UPDATE_INTERVAL_MS || streamedContent.length <= delta.length)) {
                            lastUiUpdateAtMs = now
                            OverlayService.showStreamingResult(context, "正在生成回答", streamedContent.toString())
                        }
                    }

                    override fun onComplete(content: String) {
                        if (isCurrent(job)) logPerf(job, "final result text completed length=${content.length}")
                    }
                }
            )
            if (!isCurrent(job)) return
            AssistSessionStore.append(session.id, userPrompt, result.content)
            logPerf(job, "model response received")
            mainHandler.post {
                if (!isCurrent(job)) return@post
                OverlayService.showResult(
                    context,
                    result.title,
                    result.summary,
                    result.content,
                    canContinue = result.finishReason.equals("length", ignoreCase = true)
                )
                logPerf(job, "result shown")
                notifyFinished(job)
            }
        } catch (error: Exception) {
            if (isCurrent(job)) {
                reportModelRequestFailure(context, job, error, screenContext)
            }
        } finally {
            synchronized(lock) {
                if (activeJob === job) job.call = null
            }
        }
    }

    private fun reportModelRequestFailure(
        context: Context,
        job: AssistJob,
        error: Exception,
        screenContext: ScreenContext
    ) {
        mainHandler.post {
            if (!isCurrent(job)) return@post
            val content = buildString {
                appendLine("模型请求失败，未收到 AI 回复。")
                appendLine()
                appendLine(error.message ?: error.javaClass.simpleName)
                if (screenContext.rawText.isNotBlank()) {
                    appendLine()
                    appendLine("本次已获取到的屏幕文字：")
                    append(screenContext.rawText.take(MAX_FAILURE_TEXT_LENGTH))
                    if (screenContext.rawText.length > MAX_FAILURE_TEXT_LENGTH) append("\n...（内容过长，已截断）")
                }
            }
            OverlayService.showResult(context, "模型请求失败", "可重试或检查模型配置。", content)
            notifyFinished(job)
        }
    }

    private fun reportError(context: Context, job: AssistJob, message: String) {
        mainHandler.post {
            if (!isCurrent(job)) return@post
            OverlayService.showError(context, message)
            notifyFinished(job)
        }
    }

    private fun notifyFinished(job: AssistJob) {
        if (!isCurrent(job)) return
        synchronized(lock) {
            if (activeJob === job) finishPending = true
        }
        mainHandler.post {
            val callbacks = uiCallbacks ?: return@post
            if (consumeFinishPending()) callbacks.onFinished()
        }
    }

    private fun updateState(state: AssistUiState) {
        latestState = state
        mainHandler.post { uiCallbacks?.onState(state) }
    }

    private fun notifyOcrStarted() {
        mainHandler.post { uiCallbacks?.onOcrStarted() }
    }

    private fun isCurrent(job: AssistJob): Boolean = synchronized(lock) {
        activeJob === job && activeRequestToken == job.token && !job.cancelled.get()
    }

    private fun logPerf(job: AssistJob, stage: String) {
        val elapsed = synchronized(lock) {
            if (activeJob !== job || activeRequestStartedAtMs == 0L) null
            else SystemClock.elapsedRealtime() - activeRequestStartedAtMs
        }
        if (elapsed == null) Log.d(PERF_TAG, "request#${job.token} $stage")
        else Log.d(PERF_TAG, "request#${job.token} $stage total=${elapsed}ms")
    }

    private fun consumeFinishPending(): Boolean = synchronized(lock) {
        if (!finishPending) false else {
            finishPending = false
            true
        }
    }

    private class AssistJob(val token: Int) {
        val cancelled = AtomicBoolean(false)
        @Volatile var workerFuture: Future<*>? = null
        @Volatile var imageFuture: Future<*>? = null
        @Volatile var call: AssistCallHandle? = null

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            call?.cancel()
            workerFuture?.cancel(true)
            imageFuture?.cancel(true)
        }
    }

    private const val PERF_TAG = "ScreenAskPerf"
    private const val MAX_FAILURE_TEXT_LENGTH = 4000
    private const val MAX_SHARED_IMAGE_BYTES = 15L * 1024L * 1024L
    private const val MAX_SHARED_IMAGE_EDGE = 2560
    private const val STREAM_UI_UPDATE_INTERVAL_MS = 90L
}
