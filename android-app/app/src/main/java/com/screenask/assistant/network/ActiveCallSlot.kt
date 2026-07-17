package com.screenask.assistant.network

import okhttp3.Call
import okhttp3.Response
import java.util.concurrent.atomic.AtomicReference

internal class ActiveCallSlot {
    private val active = AtomicReference<Call?>(null)

    fun cancel() {
        active.getAndSet(null)?.cancel()
    }

    fun execute(call: Call): Response {
        active.getAndSet(call)?.cancel()
        return try {
            call.execute()
        } finally {
            active.compareAndSet(call, null)
        }
    }
}
