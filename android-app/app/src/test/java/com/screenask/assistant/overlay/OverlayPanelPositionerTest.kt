package com.screenask.assistant.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPanelPositionerTest {
    private val safeArea = PanelSafeArea(left = 12, top = 42, right = 1080, bottom = 2300)

    @Test
    fun defaultPositionStartsAtSafeTopAndCentersHorizontally() {
        val position = OverlayPanelPositioner.defaultPosition(
            panelWidth = 520,
            panelHeight = 480,
            safeArea = safeArea
        )

        assertEquals(42, position.y)
        assertEquals(286, position.x)
    }

    @Test
    fun clampKeepsExpandedPanelInsideSafeArea() {
        val position = OverlayPanelPositioner.clamp(
            x = -400,
            y = 9_000,
            panelWidth = 600,
            panelHeight = 1_500,
            safeArea = safeArea
        )

        assertEquals(12, position.x)
        assertEquals(800, position.y)
    }

    @Test
    fun normalizedPositionRestoresOnDifferentPanelHeight() {
        val original = OverlayPanelPositioner.clamp(
            x = 300,
            y = 760,
            panelWidth = 520,
            panelHeight = 500,
            safeArea = safeArea
        )
        val fraction = OverlayPanelPositioner.toFraction(
            original,
            panelWidth = 520,
            panelHeight = 500,
            safeArea = safeArea
        )
        val restored = OverlayPanelPositioner.fromFraction(
            fraction,
            panelWidth = 520,
            panelHeight = 1_300,
            safeArea = safeArea
        )

        assertTrue(restored.x in safeArea.left..(safeArea.right - 520))
        assertTrue(restored.y in safeArea.top..(safeArea.bottom - 1_300))
        assertTrue(restored.y < original.y)
    }
}
