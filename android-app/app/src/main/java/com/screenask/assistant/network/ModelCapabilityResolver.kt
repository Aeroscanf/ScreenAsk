package com.screenask.assistant.network

import com.screenask.assistant.settings.ModelInputMode
import java.util.Locale

object ModelCapabilityResolver {
    fun acceptsImages(model: String, inputMode: ModelInputMode): Boolean {
        return when (inputMode) {
            ModelInputMode.TEXT_OCR -> false
            ModelInputMode.VISION -> true
            ModelInputMode.SMART_FAST -> isKnownVisionModel(model)
            ModelInputMode.AUTO -> isKnownVisionModel(model)
        }
    }

    fun isKnownVisionModel(model: String): Boolean {
        val normalized = model.lowercase(Locale.ROOT)
        return normalized.contains("qwen3.5") ||
            normalized.contains("qwen3-vl") ||
            normalized.contains("qwen-vl") ||
            normalized.contains("vl-") ||
            normalized.contains("vision") ||
            normalized.contains("omni") ||
            normalized.contains("gemini") ||
            normalized.contains("gpt-4o") ||
            normalized.contains("gpt-4.1") ||
            normalized.contains("pixtral") ||
            normalized.contains("llava") ||
            normalized.contains("internvl")
    }
}
