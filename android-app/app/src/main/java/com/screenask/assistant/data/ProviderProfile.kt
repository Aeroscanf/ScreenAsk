package com.screenask.assistant.data

import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.settings.ModelInputMode

/** Metadata for a local provider profile. API keys deliberately stay out of this value. */
data class ProviderProfile(
    val id: String,
    val label: String,
    val baseUrl: String,
    val model: String,
    val inputMode: ModelInputMode,
    val lastValidatedAt: String? = null
)

/** The resolved, in-memory-only provider connection used for one request. */
data class ProviderConnectionConfig(
    val profile: ProviderProfile,
    val apiKey: String
)

data class LegacyProviderConfig(
    val baseUrl: String,
    val model: String,
    val inputMode: ModelInputMode,
    val lastValidatedAt: String?,
    val encryptedApiKey: String
)

data class MigratedProviderProfile(
    val profile: ProviderProfile,
    val encryptedApiKey: String
)

object ProviderProfileMigration {
    const val DEFAULT_PROFILE_ID = "default"
    const val DEFAULT_PROFILE_LABEL = "默认配置"

    fun migrate(legacy: LegacyProviderConfig): MigratedProviderProfile? {
        if (legacy.baseUrl.isBlank() && legacy.model.isBlank() && legacy.encryptedApiKey.isBlank()) return null
        return MigratedProviderProfile(
            profile = ProviderProfile(
                id = DEFAULT_PROFILE_ID,
                label = DEFAULT_PROFILE_LABEL,
                baseUrl = legacy.baseUrl.trim().trimEnd('/'),
                model = legacy.model.trim(),
                inputMode = legacy.inputMode,
                lastValidatedAt = legacy.lastValidatedAt?.takeIf(String::isNotBlank)
            ),
            encryptedApiKey = legacy.encryptedApiKey
        )
    }
}

object ProviderProfileSelector {
    fun resolve(
        operation: AssistOperation,
        bindings: Map<AssistOperation, String>,
        activeProfileId: String?,
        knownProfileIds: Set<String>
    ): String? {
        val requestedId = bindings[operation]
        return requestedId?.takeIf(knownProfileIds::contains)
            ?: activeProfileId?.takeIf(knownProfileIds::contains)
    }
}
