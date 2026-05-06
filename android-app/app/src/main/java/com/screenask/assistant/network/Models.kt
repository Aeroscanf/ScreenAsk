package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation

data class ConfigStatus(
    val configured: Boolean,
    val baseUrl: String? = null,
    val model: String? = null,
    val maskedApiKey: String? = null,
    val lastValidatedAt: String? = null
)

data class AssistResult(
    val title: String,
    val summary: String,
    val content: String,
    val bullets: List<String>,
    val nextAction: String
)

data class AssistRequest(
    val operation: AssistOperation,
    val rawText: String,
    val scene: String,
    val userPrompt: String,
    val screenshotDataUrl: String? = null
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
    fun onFirstToken() = Unit
    fun onDelta(delta: String) = Unit
    fun onComplete(content: String) = Unit
}
