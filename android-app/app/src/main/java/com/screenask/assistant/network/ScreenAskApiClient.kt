package com.screenask.assistant.network

import android.os.SystemClock
import android.util.Log
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.data.AppPreferences
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

class ScreenAskApiClient(
    private val preferences: AppPreferences
) : AssistCallHandle {
    private val activeCall = AtomicReference<Call?>(null)

    override fun cancel() {
        activeCall.getAndSet(null)?.cancel()
    }
    fun getConfigStatus(): ConfigStatus {
        val baseUrl = preferences.getProviderBaseUrl().trim()
        val apiKey = preferences.getProviderApiKey().trim()
        val model = preferences.getProviderModel().trim()

        return ConfigStatus(
            configured = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank(),
            baseUrl = baseUrl.ifBlank { null },
            model = model.ifBlank { null },
            inputMode = preferences.getModelInputMode(),
            maskedApiKey = apiKey.takeIf { it.isNotBlank() }?.let(::maskApiKey),
            lastValidatedAt = preferences.getProviderLastValidatedAt()
        )
    }

    fun testConfig(baseUrl: String, apiKey: String, model: String) {
        val normalizedBaseUrl = normalizeBaseUrl(baseUrl)
        val normalizedApiKey = apiKey.trim()
        val normalizedModel = model.trim()
        requestCompletion(
            baseUrl = normalizedBaseUrl,
            apiKey = normalizedApiKey,
            model = normalizedModel,
            messages = listOf(ProviderMessage("user", "Reply with OK only.")),
            temperature = 0.0,
            maxTokens = 8,
            timeoutMs = 20_000,
            allowEmptyContent = true
        )
        rememberValidationIfSaved(
            baseUrl = normalizedBaseUrl,
            apiKey = normalizedApiKey,
            model = normalizedModel
        )
    }

    fun saveConfig(baseUrl: String, apiKey: String, model: String): ConfigStatus {
        val normalizedBaseUrl = normalizeBaseUrl(baseUrl)
        val normalizedApiKey = apiKey.trim()
        val normalizedModel = model.trim()
        val preservedValidationAt = if (
            isSameSavedConfig(
                baseUrl = normalizedBaseUrl,
                apiKey = normalizedApiKey,
                model = normalizedModel
            )
        ) {
            preferences.getProviderLastValidatedAt()
        } else {
            null
        }

        preferences.saveProviderConfig(
            baseUrl = normalizedBaseUrl,
            apiKey = normalizedApiKey,
            model = normalizedModel,
            validatedAt = preservedValidationAt
        )

        return getConfigStatus()
    }

    fun deleteConfig() {
        preferences.clearProviderConfig()
    }

    fun assist(request: AssistRequest): AssistResult {
        val assistStartedAtMs = SystemClock.elapsedRealtime()
        val prepared = prepareAssistCall(request)
        val effectiveRequest = prepared.request
        val messages = ProviderPromptBuilder.buildMessages(effectiveRequest)
        Log.d(
            PERF_TAG,
            "assist started operation=${effectiveRequest.operation} rawTextLength=${effectiveRequest.rawText.length} " +
                "hasImage=${!effectiveRequest.screenshotDataUrl.isNullOrBlank()}"
        )
        val content = requestCompletion(
            baseUrl = prepared.baseUrl,
            apiKey = prepared.apiKey,
            model = prepared.model,
            messages = messages,
            temperature = 0.2,
            maxTokens = maxTokensForOperation(effectiveRequest.operation, !effectiveRequest.screenshotDataUrl.isNullOrBlank()),
            timeoutMs = 45_000
        )

        Log.d(
            PERF_TAG,
            "assist completed in ${SystemClock.elapsedRealtime() - assistStartedAtMs}ms model=${prepared.model}"
        )
        return ProviderPromptBuilder.buildResult(
            operation = request.operation,
            scene = request.scene,
            model = prepared.model,
            content = content
        )
    }

    fun assistStreaming(request: AssistRequest, callbacks: AssistStreamCallbacks): AssistResult {
        val assistStartedAtMs = SystemClock.elapsedRealtime()
        val deadlineAtMs = assistStartedAtMs + ASSIST_TOTAL_DEADLINE_MS
        val prepared = prepareAssistCall(request)
        val effectiveRequest = prepared.request
        val messages = ProviderPromptBuilder.buildMessages(effectiveRequest)
        val hasImage = !effectiveRequest.screenshotDataUrl.isNullOrBlank()
        val maxTokens = maxTokensForOperation(effectiveRequest.operation, hasImage)
        val requestOptions = requestOptionsFor(prepared.baseUrl, effectiveRequest.operation)
        var firstTokenDelivered = false
        val forwardingCallbacks = object : AssistStreamCallbacks {
            override fun onThinkingStarted() = callbacks.onThinkingStarted()

            override fun onFirstToken() {
                firstTokenDelivered = true
                callbacks.onFirstToken()
            }

            override fun onDelta(delta: String) {
                callbacks.onDelta(delta)
            }

            override fun onComplete(content: String) {
                callbacks.onComplete(content)
            }
        }

        Log.d(
            PERF_TAG,
            "assist streaming started operation=${effectiveRequest.operation} " +
                "rawTextLength=${effectiveRequest.rawText.length} hasImage=$hasImage maxTokens=$maxTokens"
        )

        val content = try {
            requestCompletionStreaming(
                baseUrl = prepared.baseUrl,
                apiKey = prepared.apiKey,
                model = prepared.model,
                messages = messages,
                temperature = 0.2,
                maxTokens = maxTokens,
                deadlineAtMs = deadlineAtMs,
                callbacks = forwardingCallbacks,
                requestOptions = requestOptions
            )
        } catch (error: Exception) {
            if (firstTokenDelivered) {
                throw error
            }
            if (!isStreamCompatibilityError(error)) {
                throw error
            }
            Log.w(PERF_TAG, "streaming request failed before first token, falling back to non-stream", error)
            val remainingMs = remainingTimeMs(deadlineAtMs)
            val fallbackContent = requestCompletion(
                baseUrl = prepared.baseUrl,
                apiKey = prepared.apiKey,
                model = prepared.model,
                messages = messages,
                temperature = 0.2,
                maxTokens = maxTokens,
                timeoutMs = remainingMs,
                requestOptions = requestOptions,
                maxAttempts = 1
            )
            callbacks.onFirstToken()
            callbacks.onDelta(fallbackContent)
            callbacks.onComplete(fallbackContent)
            fallbackContent
        }

        Log.d(
            PERF_TAG,
            "assist streaming completed in ${SystemClock.elapsedRealtime() - assistStartedAtMs}ms " +
                "model=${prepared.model}"
        )
        return ProviderPromptBuilder.buildResult(
            operation = effectiveRequest.operation,
            scene = effectiveRequest.scene,
            model = prepared.model,
            content = content
        )
    }

    private fun requestCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ProviderMessage>,
        temperature: Double,
        maxTokens: Int?,
        timeoutMs: Int,
        allowEmptyContent: Boolean = false,
        requestOptions: ProviderRequestOptions = ProviderRequestOptions(),
        maxAttempts: Int = PROVIDER_REQUEST_MAX_ATTEMPTS
    ): String {
        val requestUrl = "${normalizeBaseUrl(baseUrl)}/chat/completions"
        val requestStartedAtMs = SystemClock.elapsedRealtime()
        val payload = buildCompletionPayload(
            model = model,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens,
            stream = false,
            requestOptions = requestOptions
        )

        var attempt = 1
        while (true) {
            try {
                Log.d(
                    PERF_TAG,
                    "provider request started attempt=$attempt model=$model messages=${messages.size} " +
                        "hasImage=${messages.any { message -> message.contentParts?.any { it.type == "image_url" } == true }}"
                )
                val call = httpClientFor(timeoutMs)
                    .newCall(buildRequest(requestUrl, apiKey, payload, "application/json"))
                val response = executeTracked(call)
                response.use { activeResponse ->
                    val responseText = activeResponse.body?.string().orEmpty()
                    val responseJson = parseJsonObject(responseText)
                    if (!activeResponse.isSuccessful) {
                        throw IllegalStateException(readProviderError(responseJson, activeResponse.code))
                    }

                    val content = extractContent(responseJson)
                    if (content.isBlank() && !allowEmptyContent) {
                        throw IllegalStateException("模型返回为空，请更换模型或稍后重试。")
                    }

                    Log.d(
                        PERF_TAG,
                        "provider request finished responseCode=${activeResponse.code} in " +
                            "${SystemClock.elapsedRealtime() - requestStartedAtMs}ms"
                    )
                    return content
                }
            } catch (error: Exception) {
                Log.w(
                    PERF_TAG,
                    "provider request failed attempt=$attempt in ${SystemClock.elapsedRealtime() - requestStartedAtMs}ms",
                    error
                )
                if (attempt < maxAttempts && shouldRetryRequest(error)) {
                    attempt += 1
                    Thread.sleep(PROVIDER_REQUEST_RETRY_DELAY_MS)
                    continue
                }
                throw IllegalStateException(describeRequestError(error, requestUrl), error)
            }
        }
    }

    private fun requestCompletionStreaming(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<ProviderMessage>,
        temperature: Double,
        maxTokens: Int?,
        deadlineAtMs: Long,
        callbacks: AssistStreamCallbacks,
        requestOptions: ProviderRequestOptions = ProviderRequestOptions()
    ): String {
        val requestUrl = "${normalizeBaseUrl(baseUrl)}/chat/completions"
        val requestStartedAtMs = SystemClock.elapsedRealtime()
        val payload = buildCompletionPayload(
            model = model,
            messages = messages,
            temperature = temperature,
            maxTokens = maxTokens,
            stream = true,
            requestOptions = requestOptions
        )

        var attempt = 1
        while (true) {
            var deliveredFirstToken = false
            try {
                val remainingMs = remainingTimeMs(deadlineAtMs)
                Log.d(
                    PERF_TAG,
                    "provider streaming request started attempt=$attempt model=$model messages=${messages.size} " +
                        "hasImage=${messages.any { message -> message.contentParts?.any { it.type == "image_url" } == true }}"
                )
                val call = httpClientFor(remainingMs)
                    .newCall(buildRequest(requestUrl, apiKey, payload, "text/event-stream"))
                val response = executeTracked(call)
                response.use { activeResponse ->
                    if (!activeResponse.isSuccessful) {
                        val responseText = activeResponse.body?.string().orEmpty()
                        val message = readProviderError(parseJsonObject(responseText), activeResponse.code)
                        if (activeResponse.code in STREAM_FALLBACK_HTTP_CODES) {
                            throw StreamCompatibilityException(message)
                        }
                        throw IllegalStateException(message)
                    }

                    val contentBuilder = StringBuilder()
                    var providerEventSeen = false
                    var thinkingSeen = false
                    val body = activeResponse.body ?: throw IllegalStateException("模型返回为空。")
                    BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) {
                                continue
                            }

                            val data = line.removePrefix("data:").trim()
                            if (data.isBlank()) {
                                continue
                            }
                            if (data == "[DONE]") {
                                break
                            }

                            val delta = extractStreamingDelta(parseJsonObject(data))
                            if (!providerEventSeen && (delta.content.isNotBlank() || delta.reasoning.isNotBlank())) {
                                providerEventSeen = true
                                Log.d(PERF_TAG, "provider streaming first event in ${SystemClock.elapsedRealtime() - requestStartedAtMs}ms")
                            }
                            if (!thinkingSeen && delta.reasoning.isNotBlank()) {
                                thinkingSeen = true
                                callbacks.onThinkingStarted()
                            }
                            if (delta.content.isBlank()) {
                                continue
                            }

                            if (!deliveredFirstToken) {
                                deliveredFirstToken = true
                                Log.d(
                                    PERF_TAG,
                                    "provider streaming first delta in " +
                                        "${SystemClock.elapsedRealtime() - requestStartedAtMs}ms"
                                )
                                callbacks.onFirstToken()
                            }
                            contentBuilder.append(delta.content)
                            callbacks.onDelta(delta.content)
                        }
                    }

                    val content = contentBuilder.toString().trim()
                    if (content.isBlank()) {
                        throw StreamCompatibilityException("模型流式返回为空。")
                    }

                    callbacks.onComplete(content)
                    Log.d(
                        PERF_TAG,
                        "provider streaming request finished responseCode=${activeResponse.code} in " +
                            "${SystemClock.elapsedRealtime() - requestStartedAtMs}ms"
                    )
                    return content
                }
            } catch (error: Exception) {
                if (error is StreamCompatibilityException) throw error
                Log.w(
                    PERF_TAG,
                    "provider streaming request failed attempt=$attempt in " +
                        "${SystemClock.elapsedRealtime() - requestStartedAtMs}ms",
                    error
                )
                if (!deliveredFirstToken && attempt < PROVIDER_REQUEST_MAX_ATTEMPTS && shouldRetryRequest(error)) {
                    attempt += 1
                    if (deadlineAtMs - SystemClock.elapsedRealtime() <= PROVIDER_REQUEST_RETRY_DELAY_MS) {
                        throw IllegalStateException("模型请求已超过 45 秒总时限。", error)
                    }
                    Thread.sleep(PROVIDER_REQUEST_RETRY_DELAY_MS)
                    continue
                }
                throw IllegalStateException(describeRequestError(error, requestUrl), error)
            }
        }
    }

    private fun extractContent(payload: JSONObject): String {
        val choices = payload.optJSONArray("choices") ?: return ""
        val first = choices.optJSONObject(0) ?: return ""
        val message = first.optJSONObject("message") ?: return ""
        return contentValueToText(message.opt("content")).trim()
    }

    internal fun extractStreamingDelta(payload: JSONObject): StreamingDelta {
        val choices = payload.optJSONArray("choices") ?: return StreamingDelta()
        val first = choices.optJSONObject(0) ?: return StreamingDelta()
        val delta = first.optJSONObject("delta")
        val deltaText = contentValueToText(delta?.opt("content"))
        val reasoningText = contentValueToText(delta?.opt("reasoning_content"))
        val message = first.optJSONObject("message")
        return StreamingDelta(
            content = deltaText.ifBlank { contentValueToText(message?.opt("content")) },
            reasoning = reasoningText.ifBlank { contentValueToText(message?.opt("reasoning_content")) }
        )
    }

    private fun contentValueToText(value: Any?): String {
        return when (value) {
            is String -> value
            is JSONArray -> buildString {
                for (index in 0 until value.length()) {
                    val part = value.opt(index)
                    val text = when (part) {
                        is JSONObject -> part.optString("text").trim()
                        is String -> part.trim()
                        else -> ""
                    }
                    if (text.isNotBlank()) {
                        if (isNotEmpty()) append("\n")
                        append(text)
                    }
                }
            }

            else -> ""
        }
    }

    private fun buildCompletionPayload(
        model: String,
        messages: List<ProviderMessage>,
        temperature: Double,
        maxTokens: Int?,
        stream: Boolean,
        requestOptions: ProviderRequestOptions = ProviderRequestOptions()
    ): JSONObject {
        return JSONObject()
            .put("model", model)
            .put("messages", JSONArray().apply {
                messages.forEach { message ->
                    put(buildProviderMessagePayload(message))
                }
            })
            .put("temperature", temperature)
            .put("stream", stream)
            .apply {
                if (maxTokens != null) {
                    put("max_tokens", maxTokens)
                }
                requestOptions.enableThinking?.let { put("enable_thinking", it) }
                requestOptions.thinkingBudget?.let { put("thinking_budget", it) }
            }
    }

    private fun buildRequest(
        requestUrl: String,
        apiKey: String,
        payload: JSONObject,
        accept: String
    ): Request {
        return Request.Builder()
            .url(requestUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", accept)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    private fun prepareAssistCall(request: AssistRequest): PreparedAssistCall {
        val status = getConfigStatus()
        val baseUrl = status.baseUrl ?: throw IllegalStateException("请先在设置中保存模型服务地址。")
        val model = status.model ?: throw IllegalStateException("请先在设置中保存模型名称。")
        val apiKey = preferences.getProviderApiKey().trim()

        if (apiKey.isBlank()) {
            throw IllegalStateException("请先在设置中保存 API Key。")
        }

        val screenshotDataUrl =
            request.screenshotDataUrl?.takeIf {
                ModelCapabilityResolver.acceptsImages(model, preferences.getModelInputMode())
            }
        val compactText = compactOcrText(request.rawText, request.operation)
        if (compactText.isBlank() && screenshotDataUrl.isNullOrBlank()) {
            val modelHint = if (!request.screenshotDataUrl.isNullOrBlank()) {
                "当前模型可能不支持图片输入，请改用支持视觉输入的模型，或换到能识别文字的页面。"
            } else {
                "未识别到可用于分析的屏幕文字。"
            }
            throw IllegalStateException(modelHint)
        }

        val effectiveRequest = request.copy(
            rawText = compactText,
            screenshotDataUrl = screenshotDataUrl
        )
        Log.d(
            PERF_TAG,
            "request body ready rawTextLength=${request.rawText.length}->${compactText.length} " +
                "hasImage=${!screenshotDataUrl.isNullOrBlank()}"
        )
        return PreparedAssistCall(
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            request = effectiveRequest
        )
    }

    private fun compactOcrText(rawText: String, operation: AssistOperation): String {
        val maxLength = maxOcrCharsForOperation(operation)
        val uniqueLines = LinkedHashSet<String>()
        rawText.lineSequence()
            .map { line ->
                line.trim()
                    .replace(WHITESPACE_REGEX, " ")
                    .trim()
            }
            .filter { it.isNotBlank() }
            .forEach(uniqueLines::add)

        if (uniqueLines.isEmpty()) {
            return ""
        }

        val compacted = StringBuilder()
        for (line in uniqueLines) {
            val separatorLength = if (compacted.isEmpty()) 0 else 1
            if (compacted.length + separatorLength + line.length > maxLength) {
                val remaining = maxLength - compacted.length - separatorLength
                if (remaining > MIN_TRUNCATED_LINE_CHARS) {
                    if (separatorLength > 0) {
                        compacted.append('\n')
                    }
                    compacted.append(line.take(remaining))
                }
                break
            }
            if (separatorLength > 0) {
                compacted.append('\n')
            }
            compacted.append(line)
        }
        return compacted.toString()
    }

    private fun maxOcrCharsForOperation(operation: AssistOperation): Int {
        return when (operation) {
            AssistOperation.TRANSLATE -> 7000
            AssistOperation.QUIZ_ANALYZE -> 6000
            AssistOperation.SUMMARIZE -> 5000
            AssistOperation.SIMPLIFY -> 5000
            AssistOperation.EXTRACT_KEY_POINTS -> 4200
            AssistOperation.ASK -> 4200
        }
    }

    private fun maxTokensForOperation(operation: AssistOperation, hasImage: Boolean): Int {
        val base = when (operation) {
            AssistOperation.TRANSLATE -> 1800
            AssistOperation.QUIZ_ANALYZE -> 1800
            AssistOperation.SUMMARIZE -> 900
            AssistOperation.SIMPLIFY -> 900
            AssistOperation.EXTRACT_KEY_POINTS -> 700
            AssistOperation.ASK -> 800
        }
        return if (hasImage) (base + 300).coerceAtMost(2200) else base
    }

    private fun buildProviderMessagePayload(message: ProviderMessage): JSONObject {
        val payload = JSONObject().put("role", message.role)
        val contentParts = message.contentParts?.takeIf { it.isNotEmpty() }
        return if (contentParts != null) {
            payload.put(
                "content",
                JSONArray().apply {
                    contentParts.forEach { part ->
                        put(buildProviderMessagePartPayload(part))
                    }
                }
            )
        } else {
            payload.put("content", message.textContent.orEmpty())
        }
    }

    private fun buildProviderMessagePartPayload(part: ProviderMessagePart): JSONObject {
        return when (part.type) {
            "image_url" -> JSONObject()
                .put("type", part.type)
                .put(
                    "image_url",
                    JSONObject().put("url", part.imageUrl.orEmpty())
                )

            else -> JSONObject()
                .put("type", part.type)
                .put("text", part.text.orEmpty())
        }
    }

    private fun readProviderError(payload: JSONObject, responseCode: Int): String {
        val errorObject = payload.optJSONObject("error")
        val message = errorObject?.optString("message").orEmpty().trim()
        if (message.isNotBlank()) {
            return message
        }

        payload.optString("raw").trim().takeIf { it.isNotBlank() }?.let { raw ->
            return raw
        }

        val raw = payload.toString().trim()
        return if (raw.isNotBlank() && raw != "{}") raw else "请求失败，HTTP $responseCode"
    }

    private fun parseJsonObject(text: String): JSONObject {
        if (text.isBlank()) {
            return JSONObject()
        }

        return try {
            JSONObject(text)
        } catch (_: Exception) {
            JSONObject().put("raw", text.trim())
        }
    }

    private fun describeRequestError(error: Exception, requestUrl: String): String {
        val providerHint = describeProviderHint(requestUrl)
        return when (error) {
            is IllegalStateException -> appendHint(
                error.message ?: "请求失败",
                providerHint
            )

            is UnknownHostException -> appendHint(
                "无法解析模型服务域名：${error.message}",
                providerHint
            )

            is ConnectException -> appendHint(
                "无法连接模型服务：${error.message}",
                providerHint
            )

            is SocketTimeoutException -> appendHint(
                "连接模型服务超时：$requestUrl",
                providerHint
            )

            is SSLException -> appendHint(
                "模型服务 TLS/证书校验失败：${error.message ?: error.javaClass.simpleName}",
                providerHint
            )

            is SocketException -> {
                val message = error.message.orEmpty()
                val readableMessage = if (message.contains("connection reset", ignoreCase = true)) {
                    "与模型服务的连接被对端重置（Connection reset）。这通常表示当前地址不接受该 OpenAI-compatible 请求，或网络/TLS 链路被中途断开。"
                } else {
                    "与模型服务的网络连接异常：${message.ifBlank { error.javaClass.simpleName }}"
                }
                appendHint(readableMessage, providerHint)
            }

            else -> appendHint(
                "请求模型服务失败：${error.message ?: error.javaClass.simpleName}",
                providerHint
            )
        }
    }

    private fun normalizeBaseUrl(raw: String): String {
        var normalized = raw.trim().trimEnd('/')
        require(normalized.startsWith("https://", ignoreCase = true)) {
            "为保护 API Key，模型服务地址必须使用 https://。"
        }
        val suffixes = listOf("/chat/completions", "/models")
        suffixes.forEach { suffix ->
            if (normalized.endsWith(suffix, ignoreCase = true)) {
                normalized = normalized.dropLast(suffix.length)
            }
        }
        return normalized
    }

    private fun maskApiKey(apiKey: String): String {
        return if (apiKey.length <= 5) {
            "*".repeat(apiKey.length)
        } else {
            "${apiKey.take(3)}***${apiKey.takeLast(2)}"
        }
    }

    private fun isSameSavedConfig(baseUrl: String, apiKey: String, model: String): Boolean {
        return preferences.getProviderBaseUrl().trim() == baseUrl &&
            preferences.getProviderApiKey().trim() == apiKey &&
            preferences.getProviderModel().trim() == model
    }

    private fun rememberValidationIfSaved(baseUrl: String, apiKey: String, model: String) {
        if (!isSameSavedConfig(baseUrl, apiKey, model)) {
            return
        }

        preferences.updateProviderLastValidatedAt(currentTimestamp())
    }

    private fun currentTimestamp(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    }

    private fun appendHint(message: String, hint: String?): String {
        if (hint.isNullOrBlank()) {
            return message
        }
        return "$message\n建议检查：$hint"
    }

    private fun shouldRetryRequest(error: Exception): Boolean {
        return when (error) {
            is UnknownHostException,
            is ConnectException,
            is SocketTimeoutException,
            is SocketException,
            is SSLException -> true
            else -> false
        }
    }

    private fun describeProviderHint(requestUrl: String): String? {
        val normalized = requestUrl.lowercase(Locale.ROOT)
        return when {
            normalized.contains("dashscope") && !normalized.contains("/compatible-mode/") -> {
                "千问 OpenAI-compatible base URL 应填写到 /compatible-mode/v1，例如 https://dashscope.aliyuncs.com/compatible-mode/v1"
            }

            normalized.contains("api.openai.com") && !normalized.contains("/v1/") -> {
                "OpenAI 官方 base URL 通常应填写到 /v1，例如 https://api.openai.com/v1"
            }

            normalized.contains("generativelanguage.googleapis.com") &&
                !normalized.contains("/openai/") -> {
                "Gemini OpenAI-compatible 地址通常应填写到 /v1beta/openai，例如 https://generativelanguage.googleapis.com/v1beta/openai"
            }

            else -> null
        }
    }

    private fun httpClientFor(timeoutMs: Int): OkHttpClient {
        return sharedHttpClient.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeoutMs + CALL_TIMEOUT_GRACE_MS).toLong(), TimeUnit.MILLISECONDS)
            .build()
    }

    private fun executeTracked(call: Call): okhttp3.Response {
        activeCall.getAndSet(call)?.cancel()
        return try {
            call.execute()
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    private fun remainingTimeMs(deadlineAtMs: Long): Int {
        val remaining = deadlineAtMs - SystemClock.elapsedRealtime()
        if (remaining <= 0L) {
            throw IllegalStateException("模型请求已超过 45 秒总时限。")
        }
        return remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun isStreamCompatibilityError(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is StreamCompatibilityException) return true
            current = current.cause
        }
        return false
    }

    private class StreamCompatibilityException(message: String) : IllegalStateException(message)

    private data class PreparedAssistCall(
        val baseUrl: String,
        val apiKey: String,
        val model: String,
        val request: AssistRequest
    )

    data class StreamingDelta(
        val content: String = "",
        val reasoning: String = ""
    )

    private fun requestOptionsFor(baseUrl: String, operation: AssistOperation): ProviderRequestOptions {
        if (!isAlibabaOfficialEndpoint(baseUrl)) return ProviderRequestOptions()
        return if (operation == AssistOperation.QUIZ_ANALYZE) {
            ProviderRequestOptions(enableThinking = true, thinkingBudget = 1024)
        } else {
            ProviderRequestOptions(enableThinking = false)
        }
    }

    private fun isAlibabaOfficialEndpoint(baseUrl: String): Boolean {
        val normalized = baseUrl.lowercase(Locale.ROOT)
        return normalized.contains("dashscope.aliyuncs.com") ||
            normalized.contains("maas.aliyuncs.com") ||
            normalized.contains("dashscope-intl.aliyuncs.com") ||
            normalized.contains("dashscope-us.aliyuncs.com")
    }

    companion object {
        private const val PERF_TAG = "ScreenAskPerf"
        private const val PROVIDER_REQUEST_MAX_ATTEMPTS = 2
        private const val PROVIDER_REQUEST_RETRY_DELAY_MS = 350L
        private const val CALL_TIMEOUT_GRACE_MS = 5_000
        private const val ASSIST_TOTAL_DEADLINE_MS = 45_000L
        private val STREAM_FALLBACK_HTTP_CODES = setOf(400, 404, 405, 415)
        private const val MIN_TRUNCATED_LINE_CHARS = 12
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val sharedHttpClient = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(45, TimeUnit.SECONDS)
            .build()

        fun shouldSendScreenshotForModel(model: String): Boolean {
            return ModelCapabilityResolver.isKnownVisionModel(model)
        }
    }
}
