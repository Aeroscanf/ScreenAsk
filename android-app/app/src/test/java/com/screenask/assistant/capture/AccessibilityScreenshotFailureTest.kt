package com.screenask.assistant.capture

import android.accessibilityservice.AccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Test

class AccessibilityScreenshotFailureTest {
    @Test
    fun mapsKnownScreenshotFailuresToActionableChineseMessages() {
        assertEquals(
            "截图请求过于频繁，请稍等一秒后再试。",
            ScreenAskAccessibilityService.describeScreenshotFailure(
                AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
            )
        )
        assertEquals(
            "当前页面禁止截图或包含受保护内容。",
            ScreenAskAccessibilityService.describeScreenshotFailure(
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
            )
        )
        assertEquals(
            "清晰截图服务尚未开启。",
            ScreenAskAccessibilityService.describeScreenshotFailure(
                AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS
            )
        )
    }
}
