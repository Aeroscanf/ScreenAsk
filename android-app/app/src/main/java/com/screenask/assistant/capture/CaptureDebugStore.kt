package com.screenask.assistant.capture

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

object CaptureDebugStore {
    fun save(context: Context, bitmap: Bitmap): String? {
        return runCatching {
            val fileName = "screenask-capture-${System.currentTimeMillis()}.png"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(context, bitmap, fileName)
            } else {
                saveToExternalFiles(context, bitmap, fileName)
            }
        }.getOrNull()
    }

    private fun saveToMediaStore(context: Context, bitmap: Bitmap, fileName: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(
                MediaStore.Images.Media.RELATIVE_PATH,
                "${Environment.DIRECTORY_PICTURES}/ScreenAsk"
            )
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = requireNotNull(resolver.insert(collection, values)) {
            "Could not create debug capture."
        }

        resolver.openOutputStream(uri)?.use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "Could not write debug capture."
            }
        } ?: error("Could not open debug capture output stream.")

        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return "Pictures/ScreenAsk/$fileName"
    }

    private fun saveToExternalFiles(context: Context, bitmap: Bitmap, fileName: String): String {
        val directory = File(
            requireNotNull(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)),
            "ScreenAsk"
        ).apply {
            mkdirs()
        }
        val file = File(directory, fileName)
        file.outputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                "Could not write debug capture."
            }
        }
        return file.absolutePath
    }
}
