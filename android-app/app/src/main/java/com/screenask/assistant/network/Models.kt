package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.settings.ModelInputMode

data class ConfigStatus(
    val configured: Boolean,
    val baseUrl: String? = null,
    val model: String? = null,
    val inputMode: ModelInputMode = ModelInputMode.AUTO,
    val maskedApiKey: String? = null,
    val lastValidatedAt: String? = null,
    val profileId: String? = null,
    val profileLabel: String? = null
)

data class AssistResult(
    val title: String,
    val summary: String,
    val content: String,
    val bullets: List<String>,
    val nextAction: String,
    val finishReason: String? = null
)

data class AssistRequest(
    val operation: AssistOperation,
    val rawText: String,
    val scene: String,
    val userPrompt: String,
    val screenshotDataUrl: String? = null,
    val conversation: List<ConversationTurn> = emptyList(),
    val translationTarget: String = "中文"
)

data class ConversationTurn(
    val userPrompt: String,
    val assistantContent: String
)

data class ProviderMessage(
    val role: String,
    val textContent: String? = null,
    val contentParts: List<ProviderMessagePart>? = null
)

data class ProviderMessagePart(
    val type: String,
    val text: String? = null,
    val imageUrl: String? = null
)

interface AssistStreamCallbacks {
    fun onThinkingStarted() = Unit
    fun onFirstToken() = Unit
    fun onDelta(delta: String) = Unit
    fun onComplete(content: String) = Unit
    fun onFinishReason(finishReason: String?) = Unit
}

interface AssistCallHandle {
    fun cancel()
}

data class ProviderRequestOptions(
    val enableThinking: Boolean? = null,
    val thinkingBudget: Int? = null
)
