package com.screenask.assistant.overlay

object SelectedTextInput {
    fun resolve(processText: CharSequence?, sharedText: CharSequence?): String {
        return sequenceOf(processText, sharedText)
            .mapNotNull { it?.toString()?.trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
    }
}
