package com.screenask.assistant.data

import android.content.Context
import com.screenask.assistant.settings.ModelInputMode

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("screenask_prefs", Context.MODE_PRIVATE)
    private val secretStore = SecureSecretStore()

    init {
        prefs.edit()
            .remove(KEY_LAST_OCR_TEXT)
            .remove(KEY_LAST_OCR_SCENE)
            .apply()
    }

    fun getProviderBaseUrl(): String = prefs.getString(KEY_PROVIDER_BASE_URL, "") ?: ""

    @Synchronized
    fun getProviderApiKey(): String {
        val encrypted = prefs.getString(KEY_PROVIDER_API_KEY_ENCRYPTED, null)
        if (!encrypted.isNullOrBlank()) {
            return decryptApiKey(encrypted)
        }

        val plaintext = prefs.getString(KEY_PROVIDER_API_KEY, "").orEmpty()
        if (plaintext.isBlank()) return ""
        val migrated = encryptApiKey(plaintext)
        check(decryptApiKey(migrated) == plaintext) { "API Key 安全迁移校验失败，请重新输入。" }
        prefs.edit()
            .putString(KEY_PROVIDER_API_KEY_ENCRYPTED, migrated)
            .remove(KEY_PROVIDER_API_KEY)
            .commit()
        return plaintext
    }

    fun getProviderModel(): String = prefs.getString(KEY_PROVIDER_MODEL, "") ?: ""

    fun getModelInputMode(): ModelInputMode = runCatching {
        ModelInputMode.valueOf(prefs.getString(KEY_MODEL_INPUT_MODE, ModelInputMode.AUTO.name).orEmpty())
    }.getOrDefault(ModelInputMode.AUTO)

    fun saveModelInputMode(mode: ModelInputMode) {
        prefs.edit().putString(KEY_MODEL_INPUT_MODE, mode.name).apply()
    }

    fun getProviderLastValidatedAt(): String? = prefs.getString(KEY_PROVIDER_LAST_VALIDATED_AT, null)

    fun isProviderConfigured(): Boolean {
        return getProviderBaseUrl().isNotBlank() &&
            getProviderApiKey().isNotBlank() &&
            getProviderModel().isNotBlank()
    }

    fun saveProviderConfig(baseUrl: String, apiKey: String, model: String, validatedAt: String? = null) {
        val encryptedApiKey = encryptApiKey(apiKey.trim())
        val editor = prefs.edit()
            .putString(KEY_PROVIDER_BASE_URL, baseUrl.trim().trimEnd('/'))
            .putString(KEY_PROVIDER_API_KEY_ENCRYPTED, encryptedApiKey)
            .remove(KEY_PROVIDER_API_KEY)
            .putString(KEY_PROVIDER_MODEL, model.trim())

        if (validatedAt.isNullOrBlank()) {
            editor.remove(KEY_PROVIDER_LAST_VALIDATED_AT)
        } else {
            editor.putString(KEY_PROVIDER_LAST_VALIDATED_AT, validatedAt)
        }

        editor.apply()
    }

    fun updateProviderLastValidatedAt(validatedAt: String?) {
        val editor = prefs.edit()
        if (validatedAt.isNullOrBlank()) {
            editor.remove(KEY_PROVIDER_LAST_VALIDATED_AT)
        } else {
            editor.putString(KEY_PROVIDER_LAST_VALIDATED_AT, validatedAt)
        }
        editor.apply()
    }

    fun clearProviderConfig() {
        prefs.edit()
            .remove(KEY_PROVIDER_BASE_URL)
            .remove(KEY_PROVIDER_API_KEY)
            .remove(KEY_PROVIDER_API_KEY_ENCRYPTED)
            .remove(KEY_PROVIDER_MODEL)
            .remove(KEY_PROVIDER_LAST_VALIDATED_AT)
            .apply()
    }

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

    fun getOverlayDraftPrompt(): String = prefs.getString(KEY_OVERLAY_DRAFT_PROMPT, "") ?: ""

    fun saveOverlayDraftPrompt(value: String) {
        prefs.edit().putString(KEY_OVERLAY_DRAFT_PROMPT, value.trim()).apply()
    }

    fun isOnboardingDismissed(): Boolean = prefs.getBoolean(KEY_ONBOARDING_DISMISSED, false)

    fun setOnboardingDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DISMISSED, dismissed).apply()
    }

    companion object {
        const val QWEN_CHINA_PROVIDER_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
        const val QWEN_INTL_PROVIDER_BASE_URL = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
        const val QWEN_US_PROVIDER_BASE_URL = "https://dashscope-us.aliyuncs.com/compatible-mode/v1"
        const val OPENAI_PROVIDER_BASE_URL = "https://api.openai.com/v1"
        const val GEMINI_PROVIDER_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai"
        const val DEFAULT_PROVIDER_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
        const val DEFAULT_PROVIDER_MODEL = ""

        private const val KEY_PROVIDER_BASE_URL = "provider_base_url"
        private const val KEY_PROVIDER_API_KEY = "provider_api_key"
        private const val KEY_PROVIDER_API_KEY_ENCRYPTED = "provider_api_key_encrypted_v1"
        private const val KEY_PROVIDER_MODEL = "provider_model"
        private const val KEY_MODEL_INPUT_MODE = "model_input_mode"
        private const val KEY_PROVIDER_LAST_VALIDATED_AT = "provider_last_validated_at"
        private const val KEY_LAST_OCR_TEXT = "last_ocr_text"
        private const val KEY_LAST_OCR_SCENE = "last_ocr_scene"
        private const val KEY_OVERLAY_DRAFT_PROMPT = "overlay_draft_prompt"
        private const val KEY_ONBOARDING_DISMISSED = "onboarding_dismissed"
    }
}
