package com.screenask.assistant.capture

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class CapturedFrameAnalysis(
    val isProbablyBlankFrame: Boolean,
    val isProbablyProtectedContent: Boolean,
    val isProbablyBlurry: Boolean,
    val needsOcrEnhancement: Boolean,
    val isProbablyLowQualityCapture: Boolean,
    val contrast: Int,
    val averageEdgeDelta: Int,
    val strongEdgeRatio: Int,
    val activeEdgeCoverage: Int
)

object CapturedFrameInspector {
    fun inspect(bitmap: Bitmap): CapturedFrameAnalysis {
        val width = bitmap.width.coerceAtLeast(1)
        val height = bitmap.height.coerceAtLeast(1)
        val stepX = max(1, width / SAMPLE_GRID_SIZE)
        val stepY = max(1, height / SAMPLE_GRID_SIZE)
        val xPositions = buildSamplePositions(width, stepX)
        val yPositions = buildSamplePositions(height, stepY)
        val previousRow = IntArray(xPositions.size) { INVALID_LUMA }

        var samples = 0
        var darkSamples = 0
        var brightSamples = 0
        var minLuma = 255
        var maxLuma = 0
        var edgePairs = 0
        var activeEdgePairs = 0
        var strongEdges = 0
        var edgeDeltaSum = 0

        for (y in yPositions) {
            var previousLumaInRow = INVALID_LUMA
            for ((columnIndex, x) in xPositions.withIndex()) {
                val pixel = bitmap.getPixel(x, y)
                val alpha = (pixel ushr 24) and 0xFF
                if (alpha < 8) {
                    previousRow[columnIndex] = INVALID_LUMA
                    previousLumaInRow = INVALID_LUMA
                    continue
                }

                val red = (pixel ushr 16) and 0xFF
                val green = (pixel ushr 8) and 0xFF
                val blue = pixel and 0xFF
                val luma = (red * 299 + green * 587 + blue * 114) / 1000

                samples += 1
                minLuma = min(minLuma, luma)
                maxLuma = max(maxLuma, luma)

                if (luma <= 16) {
                    darkSamples += 1
                }
                if (luma >= 239) {
                    brightSamples += 1
                }

                if (previousLumaInRow != INVALID_LUMA) {
                    val delta = abs(luma - previousLumaInRow)
                    edgePairs += 1
                    if (delta >= ACTIVE_EDGE_DELTA) {
                        activeEdgePairs += 1
                        edgeDeltaSum += delta
                        if (delta >= STRONG_EDGE_DELTA) {
                            strongEdges += 1
                        }
                    }
                }

                val previousRowLuma = previousRow[columnIndex]
                if (previousRowLuma != INVALID_LUMA) {
                    val delta = abs(luma - previousRowLuma)
                    edgePairs += 1
                    if (delta >= ACTIVE_EDGE_DELTA) {
                        activeEdgePairs += 1
                        edgeDeltaSum += delta
                        if (delta >= STRONG_EDGE_DELTA) {
                            strongEdges += 1
                        }
                    }
                }

                previousRow[columnIndex] = luma
                previousLumaInRow = luma
            }
        }

        if (samples == 0) {
            return CapturedFrameAnalysis(
                isProbablyBlankFrame = true,
                isProbablyProtectedContent = true,
                isProbablyBlurry = false,
                needsOcrEnhancement = false,
                isProbablyLowQualityCapture = false,
                contrast = 0,
                averageEdgeDelta = 0,
                strongEdgeRatio = 0,
                activeEdgeCoverage = 0
            )
        }

        val contrast = maxLuma - minLuma
        val mostlyDark = darkSamples * 100 >= samples * 97
        val mostlyBright = brightSamples * 100 >= samples * 97
        val lowContrast = contrast <= 10
        val averageEdgeDelta = if (activeEdgePairs == 0) 0 else edgeDeltaSum / activeEdgePairs
        val strongEdgeRatio = if (activeEdgePairs == 0) 0 else strongEdges * 100 / activeEdgePairs
        val activeEdgeCoverage = if (edgePairs == 0) 0 else activeEdgePairs * 100 / edgePairs
        val isProbablyBlankFrame = (mostlyDark || mostlyBright) && lowContrast
        val isProbablyProtectedContent = mostlyDark && lowContrast
        val needsOcrEnhancement =
            !isProbablyBlankFrame &&
                !isProbablyProtectedContent &&
                contrast >= MIN_CONTRAST_FOR_ENHANCEMENT &&
                activeEdgeCoverage >= MIN_ACTIVE_EDGE_COVERAGE_FOR_ENHANCEMENT &&
                averageEdgeDelta <= MAX_AVERAGE_EDGE_DELTA_FOR_ENHANCEMENT &&
                strongEdgeRatio <= MAX_STRONG_EDGE_RATIO_FOR_ENHANCEMENT
        val isProbablyLowQualityCapture =
            needsOcrEnhancement &&
                activeEdgeCoverage >= MIN_ACTIVE_EDGE_COVERAGE_FOR_LOW_QUALITY &&
                averageEdgeDelta <= MAX_AVERAGE_EDGE_DELTA_FOR_LOW_QUALITY &&
                strongEdgeRatio <= MAX_STRONG_EDGE_RATIO_FOR_LOW_QUALITY
        val isProbablyBlurry = needsOcrEnhancement

        return CapturedFrameAnalysis(
            isProbablyBlankFrame = isProbablyBlankFrame,
            isProbablyProtectedContent = isProbablyProtectedContent,
            isProbablyBlurry = isProbablyBlurry,
            needsOcrEnhancement = needsOcrEnhancement,
            isProbablyLowQualityCapture = isProbablyLowQualityCapture,
            contrast = contrast,
            averageEdgeDelta = averageEdgeDelta,
            strongEdgeRatio = strongEdgeRatio,
            activeEdgeCoverage = activeEdgeCoverage
        )
    }

    private fun buildSamplePositions(size: Int, step: Int): IntArray {
        val positions = ArrayList<Int>()
        var current = 0
        while (current < size) {
            positions += current
            current += step
        }
        val lastIndex = size - 1
        if (positions.isEmpty() || positions.last() != lastIndex) {
            positions += lastIndex
        }
        return positions.toIntArray()
    }

    private const val SAMPLE_GRID_SIZE = 36
    private const val INVALID_LUMA = -1
    private const val ACTIVE_EDGE_DELTA = 6
    private const val STRONG_EDGE_DELTA = 28
    private const val MIN_CONTRAST_FOR_ENHANCEMENT = 16
    private const val MIN_ACTIVE_EDGE_COVERAGE_FOR_ENHANCEMENT = 2
    private const val MAX_AVERAGE_EDGE_DELTA_FOR_ENHANCEMENT = 30
    private const val MAX_STRONG_EDGE_RATIO_FOR_ENHANCEMENT = 60
    private const val MIN_ACTIVE_EDGE_COVERAGE_FOR_LOW_QUALITY = 4
    private const val MAX_AVERAGE_EDGE_DELTA_FOR_LOW_QUALITY = 13
    private const val MAX_STRONG_EDGE_RATIO_FOR_LOW_QUALITY = 15
}
