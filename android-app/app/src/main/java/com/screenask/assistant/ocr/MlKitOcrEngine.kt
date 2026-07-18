package com.screenask.assistant.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.screenask.assistant.capture.CapturedFrameAnalysis
import com.screenask.assistant.capture.CapturedFrameInspector
import kotlin.math.roundToInt

class MlKitOcrEngine : OcrEngine {
    private val recognizer = TextRecognition.getClient(
        ChineseTextRecognizerOptions.Builder().build()
    )

    override fun recognize(bitmap: Bitmap, callback: (Result<OcrResult>) -> Unit) {
        recognize(bitmap, { false }, callback)
    }

    override fun recognize(
        bitmap: Bitmap,
        isCancelled: () -> Boolean,
        callback: (Result<OcrResult>) -> Unit
    ) {
        if (isCancelled()) {
            callback(Result.failure(OcrCancelledException()))
            return
        }
        val startedAtMs = SystemClock.elapsedRealtime()
        val ocrBitmap = buildFastOcrBitmap(bitmap)
        val frameAnalysis = CapturedFrameInspector.inspect(ocrBitmap)
        Log.d(
            PERF_TAG,
            "ocr started size=${bitmap.width}x${bitmap.height} fastInput=${ocrBitmap.width}x${ocrBitmap.height} " +
                "enhance=${frameAnalysis.needsOcrEnhancement} lowQuality=${frameAnalysis.isProbablyLowQualityCapture}"
        )

        recognizeCandidate(ocrBitmap, "original", isCancelled) { originalResult ->
            if (isCancelled()) {
                recycleFastOcrBitmap(ocrBitmap, bitmap)
                callback(Result.failure(OcrCancelledException()))
                return@recognizeCandidate
            }
            val originalScore = scoreResult(originalResult)
            if (hasOriginalFastAccept(originalResult, frameAnalysis, originalScore)) {
                Log.d(PERF_TAG, "ocr fast result accepted score=$originalScore")
                recycleFastOcrBitmap(ocrBitmap, bitmap)
                finishRecognition(
                    result = originalResult,
                    source = "original_fast",
                    startedAtMs = startedAtMs,
                    callback = callback
                )
                return@recognizeCandidate
            }

            Log.d(PERF_TAG, "ocr fast result fallback score=$originalScore")
            recycleFastOcrBitmap(ocrBitmap, bitmap)
            val fallbackAnalysis =
                if (ocrBitmap === bitmap) frameAnalysis else CapturedFrameInspector.inspect(bitmap)
            maybeRunEnhancedPass(bitmap, fallbackAnalysis, originalResult, originalScore, isCancelled) { fullOutcome ->
                maybeRunTilePass(bitmap, fallbackAnalysis, fullOutcome, isCancelled) { finalOutcome ->
                    finishRecognition(
                        result = finalizeResult(finalOutcome.result, fallbackAnalysis),
                        source = finalOutcome.source,
                        startedAtMs = startedAtMs,
                        callback = callback
                    )
                }
            }
        }
    }

    private fun maybeRunEnhancedPass(
        bitmap: Bitmap,
        analysis: CapturedFrameAnalysis,
        originalResult: Result<OcrResult>,
        originalScore: Int,
        isCancelled: () -> Boolean,
        callback: (RecognizeOutcome) -> Unit
    ) {
        if (isCancelled()) {
            callback(RecognizeOutcome(Result.failure(OcrCancelledException()), "cancelled"))
            return
        }
        if (!shouldTryEnhancedPass(analysis, originalResult, originalScore)) {
            callback(RecognizeOutcome(originalResult, "original"))
            return
        }

        val enhancedBitmap = buildEnhancedBitmap(bitmap, analysis)
        if (enhancedBitmap == null) {
            callback(RecognizeOutcome(originalResult, "original"))
            return
        }

        recognizeCandidate(enhancedBitmap, "enhanced", isCancelled) { enhancedResult ->
            val bestResult = chooseBetterResult(originalResult, enhancedResult)
            val chosenSource = if (bestResult == enhancedResult) "enhanced" else "original"
            enhancedBitmap.recycle()
            callback(RecognizeOutcome(bestResult, chosenSource))
        }
    }

    private fun maybeRunTilePass(
        bitmap: Bitmap,
        analysis: CapturedFrameAnalysis,
        currentBest: RecognizeOutcome,
        isCancelled: () -> Boolean,
        callback: (RecognizeOutcome) -> Unit
    ) {
        if (isCancelled()) {
            callback(RecognizeOutcome(Result.failure(OcrCancelledException()), "cancelled"))
            return
        }
        val currentScore = scoreResult(currentBest.result)
        if (hasFastExitText(currentBest.result, analysis, currentScore)) {
            Log.d(PERF_TAG, "ocr tiled pass skipped by fast-exit score=$currentScore")
            callback(currentBest)
            return
        }
        if (!shouldTryTilePass(bitmap, analysis, currentBest.result, currentScore)) {
            callback(currentBest)
            return
        }

        val tileSpecs = buildTileSpecs(bitmap)
        if (tileSpecs.isEmpty()) {
            callback(currentBest)
            return
        }

        Log.d(
            PERF_TAG,
            "ocr tiled pass started tiles=${tileSpecs.size} source=${bitmap.width}x${bitmap.height} " +
                "sourceBytes~${bitmap.byteCount}"
        )
        recognizeTiles(bitmap, tileSpecs, 0, mutableListOf(), isCancelled) { tiledResult ->
            val tiledScore = scoreResult(tiledResult)
            val bestOutcome =
                if (tiledScore > currentScore) {
                    RecognizeOutcome(tiledResult, "tiled")
                } else {
                    currentBest
                }
            callback(bestOutcome)
        }
    }

    private fun recognizeTiles(
        sourceBitmap: Bitmap,
        tileSpecs: List<Rect>,
        index: Int,
        recognizedTexts: MutableList<String>,
        isCancelled: () -> Boolean,
        callback: (Result<OcrResult>) -> Unit
    ) {
        if (isCancelled()) {
            callback(Result.failure(OcrCancelledException()))
            return
        }
        if (index >= tileSpecs.size) {
            val mergedText = mergeRecognizedTexts(recognizedTexts)
            callback(
                Result.success(
                    OcrResult(
                        rawText = mergedText,
                        scene = if (mergedText.isBlank()) "image_only" else detectScene(mergedText),
                        source = "tiled"
                    )
                )
            )
            return
        }

        val startedAtMs = SystemClock.elapsedRealtime()
        val rect = tileSpecs[index]
        val cropped = Bitmap.createBitmap(
            sourceBitmap,
            rect.left,
            rect.top,
            rect.width(),
            rect.height()
        )
        val tile = buildTileBitmap(cropped)
        if (tile !== cropped) cropped.recycle()
        Log.d(
            PERF_TAG,
            "ocr tile ${index + 1}/${tileSpecs.size} input=${rect.width()}x${rect.height()} " +
                "prepared=${tile.width}x${tile.height} peakBytes~${sourceBitmap.byteCount + tile.byteCount}"
        )
        recognizeCandidate(tile, "tile_${index + 1}", isCancelled) { tileResult ->
            if (!tile.isRecycled) tile.recycle()
            Log.d(
                PERF_TAG,
                "ocr tile ${index + 1}/${tileSpecs.size} finished in " +
                    "${SystemClock.elapsedRealtime() - startedAtMs}ms"
            )
            tileResult.getOrNull()
                ?.rawText
                ?.takeIf { it.isNotBlank() }
                ?.let(recognizedTexts::add)

            recognizeTiles(
                sourceBitmap = sourceBitmap,
                tileSpecs = tileSpecs,
                index = index + 1,
                recognizedTexts = recognizedTexts,
                isCancelled = isCancelled,
                callback = callback
            )
        }
    }

    private fun mergeRecognizedTexts(recognizedTexts: List<String>): String {
        if (recognizedTexts.isEmpty()) {
            return ""
        }

        val uniqueLines = LinkedHashSet<String>()
        recognizedTexts.forEach { text ->
            text.lineSequence()
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .forEach(uniqueLines::add)
        }
        return uniqueLines.joinToString("\n")
    }

    private fun recognizeCandidate(
        bitmap: Bitmap,
        source: String,
        isCancelled: () -> Boolean,
        callback: (Result<OcrResult>) -> Unit
    ) {
        val image = InputImage.fromBitmap(bitmap, 0)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                if (isCancelled()) {
                    callback(Result.failure(OcrCancelledException()))
                    return@addOnSuccessListener
                }
                val rawText = visionText.text.trim()
                Log.d(
                    PERF_TAG,
                    "ocr $source succeeded rawTextLength=${rawText.length} score=${scoreText(rawText)}"
                )
                callback(
                    Result.success(
                        OcrResult(
                            rawText = rawText,
                            scene = if (rawText.isBlank()) "image_only" else detectScene(rawText),
                            source = source
                        )
                    )
                )
            }
            .addOnFailureListener { error ->
                if (isCancelled()) {
                    callback(Result.failure(OcrCancelledException()))
                    return@addOnFailureListener
                }
                Log.w(PERF_TAG, "ocr $source failed", error)
                callback(Result.failure(error))
            }
    }

    private fun finishRecognition(
        result: Result<OcrResult>,
        source: String,
        startedAtMs: Long,
        callback: (Result<OcrResult>) -> Unit
    ) {
        val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
        if (result.isSuccess) {
            val rawText = result.getOrNull()?.rawText.orEmpty()
            Log.d(
                PERF_TAG,
                "ocr finished source=$source in ${elapsedMs}ms rawTextLength=${rawText.length} score=${scoreText(rawText)}"
            )
        } else {
            Log.w(
                PERF_TAG,
                "ocr finished source=$source in ${elapsedMs}ms with error=${result.exceptionOrNull()?.message}"
            )
        }
        callback(result.map { it.copy(source = source) })
    }

    private fun hasOriginalFastAccept(
        result: Result<OcrResult>,
        analysis: CapturedFrameAnalysis,
        score: Int
    ): Boolean {
        if (result.isFailure) {
            return false
        }

        val rawText = result.getOrNull()?.rawText.orEmpty()
        val meaningfulChars = countMeaningfulChars(rawText)
        val scene = detectScene(rawText)
        val requiredScore = when {
            scene == "quiz" -> MIN_ORIGINAL_FAST_QUIZ_SCORE
            analysis.needsOcrEnhancement -> MIN_ORIGINAL_FAST_ENHANCED_SCORE
            else -> MIN_ORIGINAL_FAST_TEXT_SCORE
        }
        val requiredChars = when {
            scene == "quiz" -> MIN_ORIGINAL_FAST_QUIZ_MEANINGFUL_CHARS
            analysis.needsOcrEnhancement -> MIN_ORIGINAL_FAST_ENHANCED_MEANINGFUL_CHARS
            else -> MIN_ORIGINAL_FAST_MEANINGFUL_CHARS
        }

        return meaningfulChars >= requiredChars && score >= requiredScore
    }

    private fun shouldTryEnhancedPass(
        analysis: CapturedFrameAnalysis,
        originalResult: Result<OcrResult>,
        originalScore: Int
    ): Boolean {
        return analysis.needsOcrEnhancement &&
            (originalResult.isFailure || originalScore < MIN_ACCEPTABLE_TEXT_SCORE)
    }

    private fun shouldTryTilePass(
        bitmap: Bitmap,
        analysis: CapturedFrameAnalysis,
        bestResult: Result<OcrResult>,
        bestScore: Int
    ): Boolean {
        if (maxOf(bitmap.width, bitmap.height) < MIN_TILE_PASS_LONG_EDGE) {
            return false
        }

        val rawText = bestResult.getOrNull()?.rawText.orEmpty()
        val meaningfulChars = countMeaningfulChars(rawText)
        return bestResult.isFailure ||
            bestScore < MIN_TILE_PASS_SCORE ||
            (analysis.needsOcrEnhancement && meaningfulChars < MIN_MEANINGFUL_CHARS_FOR_SKIP_TILE)
    }

    private fun hasFastExitText(
        result: Result<OcrResult>,
        analysis: CapturedFrameAnalysis,
        score: Int
    ): Boolean {
        if (result.isFailure) {
            return false
        }

        val rawText = result.getOrNull()?.rawText.orEmpty()
        val meaningfulChars = countMeaningfulChars(rawText)
        if (meaningfulChars < MIN_FAST_EXIT_MEANINGFUL_CHARS) {
            return false
        }

        val requiredScore =
            if (analysis.needsOcrEnhancement) {
                MIN_FAST_EXIT_ENHANCED_TEXT_SCORE
            } else {
                MIN_FAST_EXIT_TEXT_SCORE
            }
        return score >= requiredScore
    }

    private fun chooseBetterResult(
        originalResult: Result<OcrResult>,
        enhancedResult: Result<OcrResult>
    ): Result<OcrResult> {
        if (originalResult.isFailure) {
            return enhancedResult
        }
        if (enhancedResult.isFailure) {
            return originalResult
        }

        val originalScore = scoreResult(originalResult)
        val enhancedScore = scoreResult(enhancedResult)
        return if (enhancedScore > originalScore) enhancedResult else originalResult
    }

    private fun finalizeResult(
        result: Result<OcrResult>,
        analysis: CapturedFrameAnalysis
    ): Result<OcrResult> {
        if (result.isFailure) {
            return result
        }

        val score = scoreResult(result)
        val rawText = result.getOrNull()?.rawText.orEmpty()
        return if (
            score < MIN_RELIABLE_TEXT_SCORE &&
            (analysis.isProbablyLowQualityCapture || (analysis.needsOcrEnhancement && rawText.isBlank()))
        ) {
            Result.failure(LowQualityImageException(LOW_QUALITY_CAPTURE_MESSAGE))
        } else {
            result
        }
    }

    private fun scoreResult(result: Result<OcrResult>): Int {
        return scoreText(result.getOrNull()?.rawText.orEmpty())
    }

    private fun scoreText(rawText: String): Int {
        if (rawText.isBlank()) {
            return 0
        }

        val meaningfulChars = countMeaningfulChars(rawText)
        val lineCount = rawText.lineSequence().count { line -> line.isNotBlank() }
        return meaningfulChars * 2 + lineCount * 4
    }

    private fun countMeaningfulChars(rawText: String): Int {
        return rawText.count { char ->
            char.isLetterOrDigit() || isCjk(char)
        }
    }

    private fun isCjk(char: Char): Boolean {
        return char.code in 0x4E00..0x9FFF
    }

    private fun buildEnhancedBitmap(
        bitmap: Bitmap,
        analysis: CapturedFrameAnalysis
    ): Bitmap? {
        if (!analysis.needsOcrEnhancement) {
            return null
        }
        return prepareBitmapForOcr(bitmap, ENHANCED_MIN_SHORT_EDGE)
    }

    private fun buildFastOcrBitmap(bitmap: Bitmap): Bitmap {
        val longEdge = maxOf(bitmap.width, bitmap.height)
        if (longEdge <= FAST_OCR_LONG_EDGE) {
            return bitmap
        }

        val scale = FAST_OCR_LONG_EDGE.toFloat() / longEdge.toFloat()
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaledBitmap = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        Log.d(
            PERF_TAG,
            "ocr fast input scaled ${bitmap.width}x${bitmap.height} -> " +
                "${scaledBitmap.width}x${scaledBitmap.height}"
        )
        return scaledBitmap
    }

    private fun recycleFastOcrBitmap(ocrBitmap: Bitmap, originalBitmap: Bitmap) {
        if (ocrBitmap !== originalBitmap) {
            ocrBitmap.recycle()
        }
    }

    private fun buildTileSpecs(bitmap: Bitmap): List<Rect> {
        val tiles = ArrayList<Rect>()
        if (bitmap.height >= bitmap.width) {
            val bandHeight = (bitmap.height * TILE_BAND_RATIO).roundToInt()
                .coerceAtLeast(1)
                .coerceAtMost(bitmap.height)
            val positions = linkedSetOf(
                0,
                ((bitmap.height - bandHeight) / 2).coerceAtLeast(0),
                (bitmap.height - bandHeight).coerceAtLeast(0)
            )
            positions.forEach { top ->
                tiles += Rect(0, top, bitmap.width, top + bandHeight)
            }
        } else {
            val bandWidth = (bitmap.width * TILE_BAND_RATIO).roundToInt()
                .coerceAtLeast(1)
                .coerceAtMost(bitmap.width)
            val positions = linkedSetOf(
                0,
                ((bitmap.width - bandWidth) / 2).coerceAtLeast(0),
                (bitmap.width - bandWidth).coerceAtLeast(0)
            )
            positions.forEach { left ->
                tiles += Rect(left, 0, left + bandWidth, bitmap.height)
            }
        }
        return tiles
    }

    private fun buildTileBitmap(tile: Bitmap): Bitmap {
        val tileAnalysis = CapturedFrameInspector.inspect(tile)
        return if (!tileAnalysis.needsOcrEnhancement && minOf(tile.width, tile.height) >= TILE_MIN_SHORT_EDGE) {
            tile
        } else {
            prepareBitmapForOcr(tile, TILE_MIN_SHORT_EDGE)
        }
    }

    private fun prepareBitmapForOcr(
        bitmap: Bitmap,
        targetMinShortEdge: Int
    ): Bitmap {
        val shortEdge = minOf(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale =
            if (shortEdge >= targetMinShortEdge) {
                1f
            } else {
                targetMinShortEdge.toFloat() / shortEdge.toFloat()
            }
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaledBitmap =
            if (targetWidth == bitmap.width && targetHeight == bitmap.height) {
                bitmap
            } else {
                Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, false)
            }

        val enhancedBitmap = scaledBitmap.toHighContrastGrayscale().sharpenForText()
        if (scaledBitmap !== bitmap) {
            scaledBitmap.recycle()
        }

        Log.d(
            PERF_TAG,
            "ocr preprocessing applied ${bitmap.width}x${bitmap.height} -> " +
                "${enhancedBitmap.width}x${enhancedBitmap.height}"
        )
        return enhancedBitmap
    }

    private fun Bitmap.toHighContrastGrayscale(): Bitmap {
        val width = width
        val height = height
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)

        var minLuma = 255
        var maxLuma = 0
        for (index in pixels.indices) {
            val pixel = pixels[index]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 0) {
                continue
            }
            val luma = pixel.toLuma()
            if (luma < minLuma) {
                minLuma = luma
            }
            if (luma > maxLuma) {
                maxLuma = luma
            }
        }

        val range = (maxLuma - minLuma).coerceAtLeast(1)
        for (index in pixels.indices) {
            val pixel = pixels[index]
            val alpha = (pixel ushr 24) and 0xFF
            if (alpha == 0) {
                continue
            }

            val luma = pixel.toLuma()
            val normalized = ((luma - minLuma) * 255 / range).coerceIn(0, 255)
            val contrasted =
                (((normalized - 128) * CONTRAST_BOOST) + 128).roundToInt().coerceIn(0, 255)
            val boosted =
                when {
                    contrasted <= LOW_CLAMP_THRESHOLD -> 0
                    contrasted >= HIGH_CLAMP_THRESHOLD -> 255
                    else -> contrasted
                }

            pixels[index] =
                (alpha shl 24) or
                    (boosted shl 16) or
                    (boosted shl 8) or
                    boosted
        }

        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun Bitmap.sharpenForText(): Bitmap {
        val width = width
        val height = height
        if (width < 3 || height < 3) {
            val copied = copy(Bitmap.Config.ARGB_8888, false)
            recycle()
            return copied
        }

        val input = IntArray(width * height)
        val output = IntArray(width * height)
        getPixels(input, 0, width, 0, 0, width, height)

        for (y in 0 until height) {
            for (x in 0 until width) {
                val index = y * width + x
                val pixel = input[index]
                val alpha = (pixel ushr 24) and 0xFF
                if (alpha == 0 || x == 0 || y == 0 || x == width - 1 || y == height - 1) {
                    output[index] = pixel
                    continue
                }

                val center = input[index] and 0xFF
                val north = input[index - width] and 0xFF
                val south = input[index + width] and 0xFF
                val west = input[index - 1] and 0xFF
                val east = input[index + 1] and 0xFF
                val sharpened =
                    (center * SHARPEN_CENTER_WEIGHT -
                        north * SHARPEN_NEIGHBOR_WEIGHT -
                        south * SHARPEN_NEIGHBOR_WEIGHT -
                        west * SHARPEN_NEIGHBOR_WEIGHT -
                        east * SHARPEN_NEIGHBOR_WEIGHT)
                        .coerceIn(0, 255)

                output[index] =
                    (alpha shl 24) or
                        (sharpened shl 16) or
                        (sharpened shl 8) or
                        sharpened
            }
        }

        recycle()
        return Bitmap.createBitmap(output, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun Int.toLuma(): Int {
        val red = (this ushr 16) and 0xFF
        val green = (this ushr 8) and 0xFF
        val blue = this and 0xFF
        return (red * 299 + green * 587 + blue * 114) / 1000
    }

    private fun detectScene(rawText: String): String {
        val lower = rawText.lowercase()
        val hasOptionA = "a." in lower || "a " in lower
        val hasOptionB = "b." in lower || "b " in lower

        return when {
            hasOptionA &&
                hasOptionB &&
                (lower.contains("correct answer") ||
                    lower.contains("answer") ||
                    lower.contains("analysis")) -> "quiz"

            rawText.any { it in 'A'..'Z' || it in 'a'..'z' } &&
                rawText.count { it in 'A'..'Z' || it in 'a'..'z' } > rawText.length / 3 -> "translation_candidate"

            else -> "unknown"
        }
    }

    companion object {
        private const val PERF_TAG = "ScreenAskPerf"
        private const val FAST_OCR_LONG_EDGE = 1920
        private const val ENHANCED_MIN_SHORT_EDGE = 2400
        private const val MIN_ACCEPTABLE_TEXT_SCORE = 40
        private const val MIN_ORIGINAL_FAST_TEXT_SCORE = 72
        private const val MIN_ORIGINAL_FAST_ENHANCED_SCORE = 112
        private const val MIN_ORIGINAL_FAST_QUIZ_SCORE = 120
        private const val MIN_ORIGINAL_FAST_MEANINGFUL_CHARS = 24
        private const val MIN_ORIGINAL_FAST_ENHANCED_MEANINGFUL_CHARS = 40
        private const val MIN_ORIGINAL_FAST_QUIZ_MEANINGFUL_CHARS = 48
        private const val MIN_FAST_EXIT_TEXT_SCORE = 56
        private const val MIN_FAST_EXIT_ENHANCED_TEXT_SCORE = 96
        private const val MIN_FAST_EXIT_MEANINGFUL_CHARS = 24
        private const val MIN_TILE_PASS_LONG_EDGE = 1600
        private const val MIN_TILE_PASS_SCORE = 72
        private const val MIN_MEANINGFUL_CHARS_FOR_SKIP_TILE = 24
        private const val TILE_BAND_RATIO = 0.52f
        private const val TILE_MIN_SHORT_EDGE = 1800
        private const val MIN_RELIABLE_TEXT_SCORE = 10
        private const val CONTRAST_BOOST = 1.45f
        private const val LOW_CLAMP_THRESHOLD = 38
        private const val HIGH_CLAMP_THRESHOLD = 224
        private const val SHARPEN_CENTER_WEIGHT = 5
        private const val SHARPEN_NEIGHBOR_WEIGHT = 1
        private const val LOW_QUALITY_CAPTURE_MESSAGE =
            "当前截图细节不足，OCR 无法可靠识别文字。这通常表示当前 App 通过系统截图返回了降质画面，或截图里的文字过小过虚。"
    }

    private data class RecognizeOutcome(
        val result: Result<OcrResult>,
        val source: String
    )
}
