package com.screenask.assistant.network

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

object BitmapDataUrlEncoder {
    private const val MAX_SCREENSHOT_LONG_EDGE = 2560
    private const val PNG_SCREENSHOT_LONG_EDGE_LIMIT = 1600
    private const val JPEG_QUALITY = 95

    fun toScreenshotDataUrl(bitmap: Bitmap): String {
        val encodedBitmap = scaleIfNeeded(bitmap)
        return try {
            val output = ByteArrayOutputStream()
            val usePng = maxOf(encodedBitmap.width, encodedBitmap.height) <= PNG_SCREENSHOT_LONG_EDGE_LIMIT
            val format = if (usePng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val quality = if (usePng) 100 else JPEG_QUALITY
            val mimeType = if (usePng) "image/png" else "image/jpeg"
            encodedBitmap.compress(format, quality, output)
            val base64 = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            "data:$mimeType;base64,$base64"
        } finally {
            if (encodedBitmap !== bitmap) {
                encodedBitmap.recycle()
            }
        }
    }

    fun toJpegDataUrl(bitmap: Bitmap): String {
        val encodedBitmap = scaleIfNeeded(bitmap)
        return try {
            val output = ByteArrayOutputStream()
            encodedBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            val base64 = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$base64"
        } finally {
            if (encodedBitmap !== bitmap) {
                encodedBitmap.recycle()
            }
        }
    }

    private fun scaleIfNeeded(bitmap: Bitmap): Bitmap {
        val longEdge = maxOf(bitmap.width, bitmap.height)
        if (longEdge <= MAX_SCREENSHOT_LONG_EDGE) {
            return bitmap
        }

        val scale = MAX_SCREENSHOT_LONG_EDGE.toFloat() / longEdge.toFloat()
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, false)
    }
}
