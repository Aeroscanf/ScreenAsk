package com.screenask.assistant.data

import android.content.Context
import android.content.SharedPreferences
import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.settings.ModelInputMode
import java.util.UUID

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("screenask_prefs", Context.MODE_PRIVATE)
    private val secretStore = SecureSecretStore()

    init {
        val editor = prefs.edit()
            .remove(KEY_LAST_OCR_TEXT)
            .remove(KEY_LAST_OCR_SCENE)
        // Older builds only had a boolean dismissal. Preserve that intent when migrating.
        if (
            prefs.getBoolean(KEY_ONBOARDING_DISMISSED, false) &&
            prefs.getInt(KEY_ONBOARDING_COMPLETED_VERSION, 0) < ONBOARDING_VERSION &&
            prefs.getInt(KEY_ONBOARDING_SKIPPED_VERSION, 0) < ONBOARDING_VERSION
        ) {
            editor.putInt(KEY_ONBOARDING_SKIPPED_VERSION, ONBOARDING_VERSION)
        }
        editor.apply()
    }

    fun getProfiles(): List<ProviderProfile> = synchronized(this) {
        ensureProfilesMigrated()
        profileIds()
            .mapNotNull(::readProfile)
            .sortedWith(compareBy<ProviderProfile> { it.id != getActiveProfileId() }.thenBy { it.label.lowercase() })
    }

    fun getActiveProfileId(): String? = synchronized(this) {
        ensureProfilesMigrated()
        prefs.getString(KEY_ACTIVE_PROFILE_ID, null)?.takeIf(profileIds()::contains)
            ?: profileIds().firstOrNull()
    }

    fun getActiveProfile(): ProviderProfile? = synchronized(this) {
        getActiveProfileId()?.let(::readProfile)
    }

    fun getProfileForOperation(operation: AssistOperation): ProviderProfile? = synchronized(this) {
        ensureProfilesMigrated()
        val ids = profileIds()
        val profileId = ProviderProfileSelector.resolve(
            operation = operation,
            bindings = operationBindings(),
            activeProfileId = getActiveProfileId(),
            knownProfileIds = ids
        )
        profileId?.let(::readProfile)
    }

    fun getProviderConfigForOperation(operation: AssistOperation): ProviderConnectionConfig? = synchronized(this) {
        val profile = getProfileForOperation(operation) ?: return null
        return connectionForProfile(profile)
    }

    fun getActiveProviderConnection(): ProviderConnectionConfig? = synchronized(this) {
        getActiveProfile()?.let(::connectionForProfile)
    }

    fun getOperationBindings(): Map<AssistOperation, String> = synchronized(this) {
        ensureProfilesMigrated()
        operationBindings()
    }

    fun bindOperationProfile(operation: AssistOperation, profileId: String?) = synchronized(this) {
        ensureProfilesMigrated()
        val editor = prefs.edit()
        if (profileId.isNullOrBlank()) {
            editor.remove(bindingKey(operation))
        } else {
            require(profileIds().contains(profileId)) { "指定的模型配置不存在。" }
            editor.putString(bindingKey(operation), profileId)
        }
        editor.apply()
    }

    fun activateProfile(profileId: String) = synchronized(this) {
        ensureProfilesMigrated()
        require(profileIds().contains(profileId)) { "指定的模型配置不存在。" }
        val profile = requireNotNull(readProfile(profileId))
        val encryptedApiKey = prefs.getString(profileKey(profileId, FIELD_API_KEY), null)
        val editor = prefs.edit().putString(KEY_ACTIVE_PROFILE_ID, profileId)
        syncLegacyConfig(editor, profile, encryptedApiKey)
        editor.apply()
    }

    fun saveProfile(
        profileId: String? = getActiveProfileId(),
        label: String,
        baseUrl: String,
        apiKey: String,
        model: String,
        inputMode: ModelInputMode,
        validatedAt: String? = null
    ): ProviderProfile = synchronized(this) {
        ensureProfilesMigrated()
        val id = profileId?.takeIf(profileIds()::contains) ?: UUID.randomUUID().toString()
        val existing = readProfile(id)
        val profile = ProviderProfile(
            id = id,
            label = label.trim().ifBlank { existing?.label ?: model.trim().ifBlank { ProviderProfileMigration.DEFAULT_PROFILE_LABEL } },
            baseUrl = baseUrl.trim().trimEnd('/'),
            model = model.trim(),
            inputMode = inputMode,
            lastValidatedAt = validatedAt?.takeIf(String::isNotBlank)
        )
        val encryptedApiKey = apiKey.trim()
            .takeIf(String::isNotBlank)
            ?.let(::encryptApiKey)
            ?: prefs.getString(profileKey(id, FIELD_API_KEY), null)
        val ids = profileIds().toMutableSet().apply { add(id) }
        val editor = prefs.edit().putStringSet(KEY_PROVIDER_PROFILE_IDS, ids).putString(KEY_ACTIVE_PROFILE_ID, id)
        writeProfile(editor, profile, encryptedApiKey)
        syncLegacyConfig(editor, profile, encryptedApiKey)
        editor.apply()
        profile
    }

    fun deleteProfile(profileId: String = getActiveProfileId().orEmpty()) = synchronized(this) {
        ensureProfilesMigrated()
        if (profileId.isBlank() || !profileIds().contains(profileId)) return@synchronized
        val remainingIds = profileIds().toMutableSet().apply { remove(profileId) }
        val nextActiveId = getActiveProfileId()
            ?.takeIf { it != profileId && remainingIds.contains(it) }
            ?: remainingIds.firstOrNull()
        val editor = prefs.edit().putStringSet(KEY_PROVIDER_PROFILE_IDS, remainingIds)
        PROFILE_FIELDS.forEach { field -> editor.remove(profileKey(profileId, field)) }
        AssistOperation.entries.forEach { operation ->
            if (prefs.getString(bindingKey(operation), null) == profileId) {
                editor.remove(bindingKey(operation))
            }
        }
        if (nextActiveId == null) {
            editor.remove(KEY_ACTIVE_PROFILE_ID)
            clearLegacyConfig(editor)
        } else {
            val profile = readProfile(nextActiveId)
            val encryptedApiKey = prefs.getString(profileKey(nextActiveId, FIELD_API_KEY), null)
            editor.putString(KEY_ACTIVE_PROFILE_ID, nextActiveId)
            if (profile != null) syncLegacyConfig(editor, profile, encryptedApiKey)
        }
        editor.apply()
    }

    fun getProviderBaseUrl(): String = getActiveProfile()?.baseUrl.orEmpty()

    fun getProviderApiKey(): String = getActiveProviderConnection()?.apiKey.orEmpty()

    fun getProviderModel(): String = getActiveProfile()?.model.orEmpty()

    fun getProviderModelForOperation(operation: AssistOperation): String = getProfileForOperation(operation)?.model.orEmpty()

    fun getModelInputMode(): ModelInputMode = getActiveProfile()?.inputMode ?: legacyInputMode()

    fun getModelInputModeForOperation(operation: AssistOperation): ModelInputMode =
        getProfileForOperation(operation)?.inputMode ?: legacyInputMode()

    fun saveModelInputMode(mode: ModelInputMode) = synchronized(this) {
        ensureProfilesMigrated()
        val activeProfile = getActiveProfile()
        if (activeProfile == null) {
            prefs.edit().putString(KEY_MODEL_INPUT_MODE, mode.name).apply()
            return@synchronized
        }
        val encrypted = prefs.getString(profileKey(activeProfile.id, FIELD_API_KEY), null)
        val updated = activeProfile.copy(inputMode = mode)
        val editor = prefs.edit()
        writeProfile(editor, updated, encrypted)
        syncLegacyConfig(editor, updated, encrypted)
        editor.apply()
    }

    fun getProviderLastValidatedAt(): String? = getActiveProfile()?.lastValidatedAt

    fun isProviderConfigured(): Boolean {
        val config = getProviderConfigForOperation(AssistOperation.ASK) ?: return false
        return config.profile.baseUrl.isNotBlank() && config.apiKey.isNotBlank() && config.profile.model.isNotBlank()
    }

    /** Backward-compatible single-profile entry point retained for the existing settings flow. */
    fun saveProviderConfig(baseUrl: String, apiKey: String, model: String, validatedAt: String? = null) {
        saveProfile(
            label = getActiveProfile()?.label ?: ProviderProfileMigration.DEFAULT_PROFILE_LABEL,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = model,
            inputMode = getModelInputMode(),
            validatedAt = validatedAt
        )
    }

    fun updateProviderLastValidatedAt(validatedAt: String?) = synchronized(this) {
        val activeProfile = getActiveProfile() ?: return@synchronized
        val encrypted = prefs.getString(profileKey(activeProfile.id, FIELD_API_KEY), null)
        val updated = activeProfile.copy(lastValidatedAt = validatedAt?.takeIf(String::isNotBlank))
        val editor = prefs.edit()
        writeProfile(editor, updated, encrypted)
        syncLegacyConfig(editor, updated, encrypted)
        editor.apply()
    }

    fun clearProviderConfig() {
        getActiveProfileId()?.let(::deleteProfile)
    }

    fun getTranslationTargetLanguage(): String =
        prefs.getString(KEY_TRANSLATION_TARGET_LANGUAGE, DEFAULT_TRANSLATION_TARGET).orEmpty().trim().ifBlank { DEFAULT_TRANSLATION_TARGET }

    fun saveTranslationTargetLanguage(value: String) {
        prefs.edit().putString(KEY_TRANSLATION_TARGET_LANGUAGE, value.trim().ifBlank { DEFAULT_TRANSLATION_TARGET }).apply()
    }

    fun getQuickActionOrder(): List<AssistOperation> {
        val saved = prefs.getString(KEY_QUICK_ACTION_ORDER, "").orEmpty()
            .split(',')
            .mapNotNull { raw -> AssistOperation.entries.firstOrNull { it.name == raw.trim() } }
        return (saved + DEFAULT_QUICK_ACTION_ORDER).distinct()
    }

    fun saveQuickActionOrder(order: List<AssistOperation>) {
        val normalized = (order + DEFAULT_QUICK_ACTION_ORDER).distinct()
        prefs.edit().putString(KEY_QUICK_ACTION_ORDER, normalized.joinToString(",") { it.name }).apply()
    }

    fun getOverlayDraftPrompt(): String = prefs.getString(KEY_OVERLAY_DRAFT_PROMPT, "") ?: ""

    fun saveOverlayDraftPrompt(value: String) {
        prefs.edit().putString(KEY_OVERLAY_DRAFT_PROMPT, value.trim()).apply()
    }

    fun getOverlayBubbleOnRight(): Boolean? =
        if (prefs.contains(KEY_OVERLAY_BUBBLE_ON_RIGHT)) {
            prefs.getBoolean(KEY_OVERLAY_BUBBLE_ON_RIGHT, true)
        } else {
            null
        }

    fun getOverlayBubbleVerticalFraction(): Float? =
        if (prefs.contains(KEY_OVERLAY_BUBBLE_VERTICAL_FRACTION)) {
            prefs.getFloat(KEY_OVERLAY_BUBBLE_VERTICAL_FRACTION, DEFAULT_OVERLAY_BUBBLE_VERTICAL_FRACTION)
                .coerceIn(0f, 1f)
        } else {
            null
        }

    fun saveOverlayBubblePosition(onRight: Boolean, verticalFraction: Float) {
        prefs.edit()
            .putBoolean(KEY_OVERLAY_BUBBLE_ON_RIGHT, onRight)
            .putFloat(
                KEY_OVERLAY_BUBBLE_VERTICAL_FRACTION,
                verticalFraction.coerceIn(0f, 1f)
            )
            .apply()
    }

    fun getOverlayPanelHorizontalFraction(): Float? =
        if (prefs.contains(KEY_OVERLAY_PANEL_HORIZONTAL_FRACTION) && prefs.contains(KEY_OVERLAY_PANEL_VERTICAL_FRACTION)) {
            prefs.getFloat(KEY_OVERLAY_PANEL_HORIZONTAL_FRACTION, 0.5f).coerceIn(0f, 1f)
        } else {
            null
        }

    fun getOverlayPanelVerticalFraction(): Float? =
        if (prefs.contains(KEY_OVERLAY_PANEL_HORIZONTAL_FRACTION) && prefs.contains(KEY_OVERLAY_PANEL_VERTICAL_FRACTION)) {
            prefs.getFloat(KEY_OVERLAY_PANEL_VERTICAL_FRACTION, 0f).coerceIn(0f, 1f)
        } else {
            null
        }

    fun saveOverlayPanelPosition(horizontalFraction: Float, verticalFraction: Float) {
        prefs.edit()
            .putFloat(KEY_OVERLAY_PANEL_HORIZONTAL_FRACTION, horizontalFraction.coerceIn(0f, 1f))
            .putFloat(KEY_OVERLAY_PANEL_VERTICAL_FRACTION, verticalFraction.coerceIn(0f, 1f))
            .apply()
    }

    fun onboardingState(): OnboardingState = OnboardingState(
        completedVersion = prefs.getInt(KEY_ONBOARDING_COMPLETED_VERSION, 0),
        skippedVersion = prefs.getInt(KEY_ONBOARDING_SKIPPED_VERSION, 0)
    )

    fun shouldShowOnboarding(): Boolean = onboardingState().settledVersion < ONBOARDING_VERSION

    fun completeOnboarding() {
        prefs.edit()
            .putInt(KEY_ONBOARDING_COMPLETED_VERSION, ONBOARDING_VERSION)
            .remove(KEY_ONBOARDING_SKIPPED_VERSION)
            .putBoolean(KEY_ONBOARDING_DISMISSED, true)
            .apply()
    }

    fun skipOnboarding() {
        prefs.edit()
            .putInt(KEY_ONBOARDING_SKIPPED_VERSION, ONBOARDING_VERSION)
            .putBoolean(KEY_ONBOARDING_DISMISSED, true)
            .apply()
    }

    /** Retained for compatibility with callers from builds before the versioned flow. */
    fun isOnboardingDismissed(): Boolean = !shouldShowOnboarding()

    fun setOnboardingDismissed(dismissed: Boolean) {
        if (dismissed) {
            skipOnboarding()
        } else {
            prefs.edit()
                .remove(KEY_ONBOARDING_COMPLETED_VERSION)
                .remove(KEY_ONBOARDING_SKIPPED_VERSION)
                .putBoolean(KEY_ONBOARDING_DISMISSED, false)
                .apply()
        }
    }

    @Synchronized
    private fun ensureProfilesMigrated() {
        if (prefs.getBoolean(KEY_PROFILES_MIGRATED, false)) return

        val migrated = ProviderProfileMigration.migrate(
            LegacyProviderConfig(
                baseUrl = prefs.getString(KEY_PROVIDER_BASE_URL, "").orEmpty(),
                model = prefs.getString(KEY_PROVIDER_MODEL, "").orEmpty(),
                inputMode = legacyInputMode(),
                lastValidatedAt = prefs.getString(KEY_PROVIDER_LAST_VALIDATED_AT, null),
                encryptedApiKey = legacyEncryptedApiKeyForMigration()
            )
        )
        val editor = prefs.edit().putBoolean(KEY_PROFILES_MIGRATED, true)
        if (migrated != null) {
            editor.putStringSet(KEY_PROVIDER_PROFILE_IDS, setOf(ProviderProfileMigration.DEFAULT_PROFILE_ID))
                .putString(KEY_ACTIVE_PROFILE_ID, ProviderProfileMigration.DEFAULT_PROFILE_ID)
            writeProfile(editor, migrated.profile, migrated.encryptedApiKey)
            syncLegacyConfig(editor, migrated.profile, migrated.encryptedApiKey)
        }
        editor.remove(KEY_PROVIDER_API_KEY).apply()
    }

    private fun legacyEncryptedApiKeyForMigration(): String {
        val encrypted = prefs.getString(KEY_PROVIDER_API_KEY_ENCRYPTED, null).orEmpty()
        if (encrypted.isNotBlank()) return encrypted
        val plaintext = prefs.getString(KEY_PROVIDER_API_KEY, "").orEmpty()
        if (plaintext.isBlank()) return ""
        val migrated = encryptApiKey(plaintext)
        check(decryptApiKey(migrated) == plaintext) { "API Key 安全迁移校验失败，请重新输入。" }
        return migrated
    }

    private fun profileIds(): Set<String> = prefs.getStringSet(KEY_PROVIDER_PROFILE_IDS, emptySet())
        .orEmpty()
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .toSet()

    private fun operationBindings(): Map<AssistOperation, String> = buildMap {
        AssistOperation.entries.forEach { operation ->
            prefs.getString(bindingKey(operation), null)?.trim()?.takeIf(String::isNotBlank)?.let { put(operation, it) }
        }
    }

    private fun readProfile(id: String): ProviderProfile? {
        val label = prefs.getString(profileKey(id, FIELD_LABEL), "").orEmpty()
        val baseUrl = prefs.getString(profileKey(id, FIELD_BASE_URL), "").orEmpty()
        val model = prefs.getString(profileKey(id, FIELD_MODEL), "").orEmpty()
        val hasKey = prefs.contains(profileKey(id, FIELD_API_KEY))
        if (label.isBlank() && baseUrl.isBlank() && model.isBlank() && !hasKey) return null
        val inputMode = runCatching {
            ModelInputMode.valueOf(
                prefs.getString(profileKey(id, FIELD_INPUT_MODE), ModelInputMode.AUTO.name).orEmpty()
            )
        }.getOrDefault(ModelInputMode.AUTO)
        return ProviderProfile(
            id = id,
            label = label.ifBlank { ProviderProfileMigration.DEFAULT_PROFILE_LABEL },
            baseUrl = baseUrl,
            model = model,
            inputMode = inputMode,
            lastValidatedAt = prefs.getString(profileKey(id, FIELD_LAST_VALIDATED_AT), null)
        )
    }

    private fun connectionForProfile(profile: ProviderProfile): ProviderConnectionConfig {
        val encrypted = prefs.getString(profileKey(profile.id, FIELD_API_KEY), null).orEmpty()
        return ProviderConnectionConfig(
            profile = profile,
            apiKey = encrypted.takeIf(String::isNotBlank)?.let(::decryptApiKey).orEmpty()
        )
    }

    private fun writeProfile(editor: SharedPreferences.Editor, profile: ProviderProfile, encryptedApiKey: String?) {
        editor.putString(profileKey(profile.id, FIELD_LABEL), profile.label)
            .putString(profileKey(profile.id, FIELD_BASE_URL), profile.baseUrl)
            .putString(profileKey(profile.id, FIELD_MODEL), profile.model)
            .putString(profileKey(profile.id, FIELD_INPUT_MODE), profile.inputMode.name)
        if (profile.lastValidatedAt.isNullOrBlank()) {
            editor.remove(profileKey(profile.id, FIELD_LAST_VALIDATED_AT))
        } else {
            editor.putString(profileKey(profile.id, FIELD_LAST_VALIDATED_AT), profile.lastValidatedAt)
        }
        if (encryptedApiKey.isNullOrBlank()) {
            editor.remove(profileKey(profile.id, FIELD_API_KEY))
        } else {
            editor.putString(profileKey(profile.id, FIELD_API_KEY), encryptedApiKey)
        }
    }

    private fun syncLegacyConfig(editor: SharedPreferences.Editor, profile: ProviderProfile, encryptedApiKey: String?) {
        editor.putString(KEY_PROVIDER_BASE_URL, profile.baseUrl)
            .putString(KEY_PROVIDER_MODEL, profile.model)
            .putString(KEY_MODEL_INPUT_MODE, profile.inputMode.name)
            .remove(KEY_PROVIDER_API_KEY)
        if (profile.lastValidatedAt.isNullOrBlank()) {
            editor.remove(KEY_PROVIDER_LAST_VALIDATED_AT)
        } else {
            editor.putString(KEY_PROVIDER_LAST_VALIDATED_AT, profile.lastValidatedAt)
        }
        if (encryptedApiKey.isNullOrBlank()) {
            editor.remove(KEY_PROVIDER_API_KEY_ENCRYPTED)
        } else {
            editor.putString(KEY_PROVIDER_API_KEY_ENCRYPTED, encryptedApiKey)
        }
    }

    private fun clearLegacyConfig(editor: SharedPreferences.Editor) {
        editor.remove(KEY_PROVIDER_BASE_URL)
            .remove(KEY_PROVIDER_API_KEY)
            .remove(KEY_PROVIDER_API_KEY_ENCRYPTED)
            .remove(KEY_PROVIDER_MODEL)
            .remove(KEY_MODEL_INPUT_MODE)
            .remove(KEY_PROVIDER_LAST_VALIDATED_AT)
    }

    private fun legacyInputMode(): ModelInputMode = runCatching {
        ModelInputMode.valueOf(prefs.getString(KEY_MODEL_INPUT_MODE, ModelInputMode.AUTO.name).orEmpty())
    }.getOrDefault(ModelInputMode.AUTO)

    private fun encryptApiKey(value: String): String = runCatching {
        secretStore.encrypt(value)
    }.getOrElse { error ->
        throw IllegalStateException("无法使用系统密钥库保存 API Key，请重新解锁设备后再试。", error)
    }

    private fun decryptApiKey(value: String): String = runCatching {
        secretStore.decrypt(value)
    }.getOrElse { error ->
        throw IllegalStateException("系统密钥库中的 API Key 已失效，请删除配置后重新输入。", error)
    }

    private fun profileKey(profileId: String, field: String): String = "provider_profile_${profileId}_$field"

    private fun bindingKey(operation: AssistOperation): String = "provider_profile_binding_${operation.name.lowercase()}"

    companion object {
        const val QWEN_CHINA_PROVIDER_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
        const val QWEN_INTL_PROVIDER_BASE_URL = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
        const val QWEN_US_PROVIDER_BASE_URL = "https://dashscope-us.aliyuncs.com/compatible-mode/v1"
        const val OPENAI_PROVIDER_BASE_URL = "https://api.openai.com/v1"
        const val GEMINI_PROVIDER_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai"
        const val DEFAULT_PROVIDER_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
        const val DEFAULT_PROVIDER_MODEL = ""
        const val DEFAULT_TRANSLATION_TARGET = "中文"

        private const val KEY_PROVIDER_BASE_URL = "provider_base_url"
        private const val KEY_PROVIDER_API_KEY = "provider_api_key"
        private const val KEY_PROVIDER_API_KEY_ENCRYPTED = "provider_api_key_encrypted_v1"
        private const val KEY_PROVIDER_MODEL = "provider_model"
        private const val KEY_MODEL_INPUT_MODE = "model_input_mode"
        private const val KEY_PROVIDER_LAST_VALIDATED_AT = "provider_last_validated_at"
        private const val KEY_PROFILES_MIGRATED = "provider_profiles_migrated_v1"
        private const val KEY_PROVIDER_PROFILE_IDS = "provider_profile_ids_v1"
        private const val KEY_ACTIVE_PROFILE_ID = "provider_active_profile_id_v1"
        private const val KEY_TRANSLATION_TARGET_LANGUAGE = "translation_target_language"
        private const val KEY_QUICK_ACTION_ORDER = "quick_action_order"
        private const val KEY_LAST_OCR_TEXT = "last_ocr_text"
        private const val KEY_LAST_OCR_SCENE = "last_ocr_scene"
        private const val KEY_OVERLAY_DRAFT_PROMPT = "overlay_draft_prompt"
        private const val KEY_OVERLAY_BUBBLE_ON_RIGHT = "overlay_bubble_on_right"
        private const val KEY_OVERLAY_BUBBLE_VERTICAL_FRACTION = "overlay_bubble_vertical_fraction"
        private const val KEY_OVERLAY_PANEL_HORIZONTAL_FRACTION = "overlay_panel_horizontal_fraction"
        private const val KEY_OVERLAY_PANEL_VERTICAL_FRACTION = "overlay_panel_vertical_fraction"
        private const val KEY_ONBOARDING_DISMISSED = "onboarding_dismissed"
        private const val KEY_ONBOARDING_COMPLETED_VERSION = "onboarding_completed_version"
        private const val KEY_ONBOARDING_SKIPPED_VERSION = "onboarding_skipped_version"
        private const val ONBOARDING_VERSION = 4
        private const val DEFAULT_OVERLAY_BUBBLE_VERTICAL_FRACTION = 0.32f

        private const val FIELD_LABEL = "label"
        private const val FIELD_BASE_URL = "base_url"
        private const val FIELD_API_KEY = "api_key_encrypted"
        private const val FIELD_MODEL = "model"
        private const val FIELD_INPUT_MODE = "input_mode"
        private const val FIELD_LAST_VALIDATED_AT = "last_validated_at"
        private val PROFILE_FIELDS = listOf(
            FIELD_LABEL,
            FIELD_BASE_URL,
            FIELD_API_KEY,
            FIELD_MODEL,
            FIELD_INPUT_MODE,
            FIELD_LAST_VALIDATED_AT
        )
        private val DEFAULT_QUICK_ACTION_ORDER = listOf(
            AssistOperation.ASK,
            AssistOperation.TRANSLATE,
            AssistOperation.SUMMARIZE
        )
    }
}

data class OnboardingState(
    val completedVersion: Int,
    val skippedVersion: Int
) {
    val settledVersion: Int
        get() = maxOf(completedVersion, skippedVersion)
}
