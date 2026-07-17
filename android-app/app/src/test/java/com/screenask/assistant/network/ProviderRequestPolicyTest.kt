package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRequestPolicyTest {
    @Test fun ordinaryAlibabaRequestsDisableThinking() {
        val options = ProviderRequestPolicy.optionsFor(
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            AssistOperation.ASK
        )
        assertFalse(options.enableThinking!!)
        assertNull(options.thinkingBudget)
    }

    @Test fun quizEnablesBoundedThinking() {
        val options = ProviderRequestPolicy.optionsFor(
            "https://dashscope.aliyuncs.com/compatible-mode/v1",
            AssistOperation.QUIZ_ANALYZE
        )
        assertTrue(options.enableThinking!!)
        assertEquals(1024, options.thinkingBudget)
    }

    @Test fun lookalikeDomainGetsNoProviderFields() {
        val options = ProviderRequestPolicy.optionsFor(
            "https://dashscope.aliyuncs.com.evil.example/v1",
            AssistOperation.ASK
        )
        assertNull(options.enableThinking)
    }
}
