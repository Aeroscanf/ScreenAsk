package com.screenask.assistant.data

import com.screenask.assistant.ai.AssistOperation
import com.screenask.assistant.settings.ModelInputMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderProfileSupportTest {
    @Test fun migratesLegacyConfigIntoDefaultProfile() {
        val migrated = ProviderProfileMigration.migrate(
            LegacyProviderConfig(
                baseUrl = "https://example.com/v1/",
                model = "qwen-plus",
                inputMode = ModelInputMode.SMART_FAST,
                lastValidatedAt = "2026-07-18 12:00:00",
                encryptedApiKey = "ciphertext"
            )
        )

        requireNotNull(migrated)
        assertEquals("default", migrated.profile.id)
        assertEquals("默认配置", migrated.profile.label)
        assertEquals("https://example.com/v1", migrated.profile.baseUrl)
        assertEquals(ModelInputMode.SMART_FAST, migrated.profile.inputMode)
        assertEquals("ciphertext", migrated.encryptedApiKey)
    }

    @Test fun ignoresCompletelyEmptyLegacyConfig() {
        assertNull(
            ProviderProfileMigration.migrate(
                LegacyProviderConfig("", "", ModelInputMode.AUTO, null, "")
            )
        )
    }

    @Test fun operationBindingOverridesActiveProfileWithoutFallbackToMissingBinding() {
        val ids = setOf("daily", "translate")
        val bindings = mapOf(AssistOperation.TRANSLATE to "translate", AssistOperation.ASK to "gone")

        assertEquals(
            "translate",
            ProviderProfileSelector.resolve(AssistOperation.TRANSLATE, bindings, "daily", ids)
        )
        assertEquals(
            "daily",
            ProviderProfileSelector.resolve(AssistOperation.ASK, bindings, "daily", ids)
        )
        assertTrue(ProviderProfileSelector.resolve(AssistOperation.QUIZ_ANALYZE, bindings, null, ids) == null)
    }
}
