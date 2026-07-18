package com.screenask.assistant.capture

import com.screenask.assistant.ai.AssistOperation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibleTextQualityTest {
    @Test fun acceptsDenseAccessibleTextForAsk() {
        val text = "这是一个可访问页面，包含足够多的文字信息，用于验证智能极速模式能够直接发送文字上下文。"
        assertTrue(AccessibleTextQuality.isUsable(text, 4, AssistOperation.ASK, "解释这段内容"))
    }

    @Test fun rejectsVisualQuestionEvenWhenTextIsLong() {
        val text = "这是一个可访问页面，包含足够多的文字信息，用于验证智能极速模式能够直接发送文字上下文。"
        assertFalse(AccessibleTextQuality.isUsable(text, 4, AssistOperation.ASK, "图表里的曲线代表什么？"))
    }

    @Test fun quizRequiresTextOrOptionStructure() {
        assertFalse(AccessibleTextQuality.isUsable("题干", 2, AssistOperation.QUIZ_ANALYZE, "解题"))
        assertTrue(AccessibleTextQuality.isUsable("A. 是\nB. 否", 3, AssistOperation.QUIZ_ANALYZE, "解题"))
    }
}
