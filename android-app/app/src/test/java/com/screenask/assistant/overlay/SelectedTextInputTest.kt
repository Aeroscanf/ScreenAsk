package com.screenask.assistant.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectedTextInputTest {
    @Test fun processTextTakesPriorityOverShareText() {
        assertEquals("选中文本", SelectedTextInput.resolve("  选中文本  ", "分享文本"))
    }

    @Test fun shareTextIsUsedWhenProcessTextIsBlank() {
        assertEquals("分享文本", SelectedTextInput.resolve(" ", " 分享文本 "))
    }
}
