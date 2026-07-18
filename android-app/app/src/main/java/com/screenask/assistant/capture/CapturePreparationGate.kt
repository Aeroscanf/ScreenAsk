package com.screenask.assistant.capture

import java.util.concurrent.atomic.AtomicReference

internal enum class CapturePreparationOutcome {
    READY,
    FAILED,
    TIMED_OUT,
    CANCELLED
}

/** Ensures a preparation callback, timeout, and cancellation cannot finish the same capture twice. */
internal class CapturePreparationGate {
    private val outcome = AtomicReference<CapturePreparationOutcome?>(null)

    fun resolve(value: CapturePreparationOutcome): Boolean =
        outcome.compareAndSet(null, value)

    fun current(): CapturePreparationOutcome? = outcome.get()
}
