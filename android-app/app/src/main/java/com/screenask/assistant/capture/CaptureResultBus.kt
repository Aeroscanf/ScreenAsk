package com.screenask.assistant.capture

import android.graphics.Bitmap

object CaptureResultBus {
    @Volatile
    var listener: ((Result<Bitmap>) -> Unit)? = null

    fun dispatch(result: Result<Bitmap>) {
        listener?.invoke(result)
        listener = null
    }
}

