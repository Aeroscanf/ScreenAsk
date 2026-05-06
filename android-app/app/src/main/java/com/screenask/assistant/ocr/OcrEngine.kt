package com.screenask.assistant.ocr

import android.graphics.Bitmap

data class OcrResult(
    val rawText: String,
    val scene: String = "unknown",
    val source: String = "unknown"
)

class LowQualityImageException(message: String) : IllegalStateException(message)

interface OcrEngine {
    fun recognize(bitmap: Bitmap, callback: (Result<OcrResult>) -> Unit)
}
