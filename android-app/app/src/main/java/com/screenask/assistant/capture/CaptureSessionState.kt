package com.screenask.assistant.capture

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

enum class CaptureSessionState {
    INACTIVE,
    STARTING,
    ACTIVE,
    STOPPED_BY_SYSTEM,
    ERROR
}

/** Process-local state for the single MediaProjection session owned by ScreenCaptureService. */
object CaptureSessionBus {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(CaptureSessionState) -> Unit>()

    @Volatile
    var state: CaptureSessionState = CaptureSessionState.INACTIVE
        private set

    fun update(next: CaptureSessionState) {
        state = next
        listeners.forEach { listener -> mainHandler.post { listener(next) } }
    }

    fun addListener(listener: (CaptureSessionState) -> Unit): () -> Unit {
        listeners.add(listener)
        val current = state
        mainHandler.post { listener(current) }
        return { listeners.remove(listener) }
    }

    fun awaitActive(
        timeoutMs: Long,
        callback: (CaptureSessionState) -> Unit
    ): () -> Unit {
        val completed = AtomicBoolean(false)
        lateinit var listener: (CaptureSessionState) -> Unit
        lateinit var timeout: Runnable

        fun complete(state: CaptureSessionState) {
            if (!completed.compareAndSet(false, true)) return
            listeners.remove(listener)
            mainHandler.removeCallbacks(timeout)
            mainHandler.post { callback(state) }
        }

        listener = { next ->
            if (
                next == CaptureSessionState.ACTIVE ||
                next == CaptureSessionState.ERROR ||
                next == CaptureSessionState.STOPPED_BY_SYSTEM
            ) {
                complete(next)
            }
        }
        timeout = Runnable { complete(CaptureSessionState.ERROR) }
        listeners.add(listener)

        if (state == CaptureSessionState.ACTIVE) {
            complete(CaptureSessionState.ACTIVE)
        } else {
            mainHandler.postDelayed(timeout, timeoutMs)
        }

        return {
            if (completed.compareAndSet(false, true)) {
                listeners.remove(listener)
                mainHandler.removeCallbacks(timeout)
            }
        }
    }
}
