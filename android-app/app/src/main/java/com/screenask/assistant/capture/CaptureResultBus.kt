package com.screenask.assistant.capture

import android.graphics.Bitmap
import java.util.concurrent.ConcurrentHashMap

object CaptureResultBus {
    private val listeners = ConcurrentHashMap<Long, (Result<Bitmap>) -> Unit>()

    fun register(requestId: Long, listener: (Result<Bitmap>) -> Unit) {
        listeners.put(requestId, listener)?.invoke(
            Result.failure(IllegalStateException("A newer screen capture replaced this request."))
        )
    }

    fun unregister(requestId: Long) {
        listeners.remove(requestId)
    }

    fun dispatch(requestId: Long?, result: Result<Bitmap>) {
        requestId ?: return
        listeners.remove(requestId)?.invoke(result)
    }

    fun failAll(error: Throwable) {
        val pending = listeners.entries.toList()
        listeners.clear()
        pending.forEach { (_, callback) -> callback(Result.failure(error)) }
    }
}
