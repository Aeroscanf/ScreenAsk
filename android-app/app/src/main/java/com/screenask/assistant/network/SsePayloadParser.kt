package com.screenask.assistant.network

import org.json.JSONArray
import org.json.JSONObject

object SsePayloadParser {
    fun extractDelta(payload: JSONObject): ScreenAskApiClient.StreamingDelta {
        val choices = payload.optJSONArray("choices") ?: return ScreenAskApiClient.StreamingDelta()
        val first = choices.optJSONObject(0) ?: return ScreenAskApiClient.StreamingDelta()
        val delta = first.optJSONObject("delta")
        val message = first.optJSONObject("message")
        return ScreenAskApiClient.StreamingDelta(
            content = contentToText(delta?.opt("content")).ifBlank {
                contentToText(message?.opt("content"))
            },
            reasoning = contentToText(delta?.opt("reasoning_content")).ifBlank {
                contentToText(message?.opt("reasoning_content"))
            },
            finishReason = first.optString("finish_reason").trim().ifBlank { null }
        )
    }

    private fun contentToText(value: Any?): String = when (value) {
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
                    if (isNotEmpty()) append('\n')
                    append(text)
                }
            }
        }
        else -> ""
    }
}
