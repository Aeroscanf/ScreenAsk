package com.screenask.assistant.overlay

import kotlin.math.roundToInt

/** Pure coordinate math for a draggable overlay panel inside a safe display region. */
data class PanelSafeArea(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    init {
        require(right >= left) { "right must not be smaller than left" }
        require(bottom >= top) { "bottom must not be smaller than top" }
    }
}

data class OverlayPanelPosition(val x: Int, val y: Int)

data class OverlayPanelPositionFraction(val horizontal: Float, val vertical: Float)

object OverlayPanelPositioner {
    fun defaultPosition(
        panelWidth: Int,
        panelHeight: Int,
        safeArea: PanelSafeArea
    ): OverlayPanelPosition = clamp(
        x = safeArea.left + ((safeArea.right - safeArea.left - panelWidth).coerceAtLeast(0) / 2),
        y = safeArea.top + ((safeArea.bottom - safeArea.top - panelHeight).coerceAtLeast(0) / 2),
        panelWidth = panelWidth,
        panelHeight = panelHeight,
        safeArea = safeArea
    )

    fun clamp(
        x: Int,
        y: Int,
        panelWidth: Int,
        panelHeight: Int,
        safeArea: PanelSafeArea
    ): OverlayPanelPosition {
        val minX = safeArea.left
        val minY = safeArea.top
        val maxX = (safeArea.right - panelWidth.coerceAtLeast(1)).coerceAtLeast(minX)
        val maxY = (safeArea.bottom - panelHeight.coerceAtLeast(1)).coerceAtLeast(minY)
        return OverlayPanelPosition(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))
    }

    fun toFraction(
        position: OverlayPanelPosition,
        panelWidth: Int,
        panelHeight: Int,
        safeArea: PanelSafeArea
    ): OverlayPanelPositionFraction {
        val clamped = clamp(position.x, position.y, panelWidth, panelHeight, safeArea)
        val maxX = (safeArea.right - panelWidth.coerceAtLeast(1)).coerceAtLeast(safeArea.left)
        val maxY = (safeArea.bottom - panelHeight.coerceAtLeast(1)).coerceAtLeast(safeArea.top)
        val horizontal = if (maxX == safeArea.left) 0f else (clamped.x - safeArea.left).toFloat() / (maxX - safeArea.left)
        val vertical = if (maxY == safeArea.top) 0f else (clamped.y - safeArea.top).toFloat() / (maxY - safeArea.top)
        return OverlayPanelPositionFraction(horizontal.coerceIn(0f, 1f), vertical.coerceIn(0f, 1f))
    }

    fun fromFraction(
        fraction: OverlayPanelPositionFraction,
        panelWidth: Int,
        panelHeight: Int,
        safeArea: PanelSafeArea
    ): OverlayPanelPosition {
        val maxX = (safeArea.right - panelWidth.coerceAtLeast(1)).coerceAtLeast(safeArea.left)
        val maxY = (safeArea.bottom - panelHeight.coerceAtLeast(1)).coerceAtLeast(safeArea.top)
        return clamp(
            x = safeArea.left + ((maxX - safeArea.left) * fraction.horizontal.coerceIn(0f, 1f)).roundToInt(),
            y = safeArea.top + ((maxY - safeArea.top) * fraction.vertical.coerceIn(0f, 1f)).roundToInt(),
            panelWidth = panelWidth,
            panelHeight = panelHeight,
            safeArea = safeArea
        )
    }
}
