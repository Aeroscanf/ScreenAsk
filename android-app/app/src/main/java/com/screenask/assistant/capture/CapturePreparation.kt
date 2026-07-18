package com.screenask.assistant.capture

/** Gives an overlay a chance to leave the compositor before a screenshot is requested. */
fun interface CapturePreparation {
    fun prepare(onReady: () -> Unit)
}
