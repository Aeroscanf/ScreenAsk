package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationPromptTest {
    @Test fun includesPriorTurnsBeforeCurrentContext() {
        val messages = ProviderPromptBuilder.buildMessages(
            AssistRequest(
                operation = AssistOperation.ASK,
                rawText = "屏幕正文",
                scene = "accessible_text",
                userPrompt = "继续解释第二段",
                conversation = listOf(
                    ConversationTurn("先解释第一段", "第一段说明")
                )
            )
        )

        assertEquals("system", messages.first().role)
        assertEquals("previous_user_request:\n先解释第一段", messages[1].textContent)
        assertEquals("第一段说明", messages[2].textContent)
        assertTrue(messages.last().textContent.orEmpty().contains("继续解释第二段"))
    }

    @Test fun translationPromptUsesConfiguredTargetLanguage() {
        val messages = ProviderPromptBuilder.buildMessages(
            AssistRequest(
                operation = AssistOperation.TRANSLATE,
                rawText = "Hello world",
                scene = "selected_text",
                userPrompt = "",
                translationTarget = "日语"
            )
        )

        assertTrue(messages.first().textContent.orEmpty().contains("日语"))
        assertTrue(messages.last().textContent.orEmpty().contains("翻译成日语"))
    }
}
