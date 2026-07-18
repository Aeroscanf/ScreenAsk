package com.screenask.assistant.overlay

import android.os.SystemClock
import com.screenask.assistant.network.ConversationTurn
import java.util.UUID

data class ScreenContext(
    val rawText: String,
    val scene: String,
    val screenshotDataUrl: String? = null,
    val source: Source,
    val packageName: String? = null
) {
    enum class Source {
        ACCESSIBILITY_TEXT,
        OCR,
        VISION,
        SHARED_IMAGE
    }
}

data class AssistSession(
    val id: String,
    val createdAtMs: Long,
    var lastUsedAtMs: Long,
    val context: ScreenContext,
    val turns: MutableList<ConversationTurn> = mutableListOf()
)

object AssistSessionStore {
    private const val TTL_MS = 10 * 60 * 1000L
    private const val MAX_TURNS = 4
    private const val MAX_HISTORY_CHARS = 12_000
    private var activeSession: AssistSession? = null

    @Synchronized
    fun begin(context: ScreenContext): AssistSession {
        clearExpiredLocked()
        activeSession = AssistSession(
            id = UUID.randomUUID().toString(),
            createdAtMs = SystemClock.elapsedRealtime(),
            lastUsedAtMs = SystemClock.elapsedRealtime(),
            context = context
        )
        return activeSession!!
    }

    @Synchronized
    fun current(): AssistSession? {
        clearExpiredLocked()
        return activeSession?.also { it.lastUsedAtMs = SystemClock.elapsedRealtime() }
    }

    @Synchronized
    fun append(sessionId: String, prompt: String, content: String) {
        val session = current()?.takeIf { it.id == sessionId } ?: return
        if (content.isBlank()) return
        session.turns += ConversationTurn(prompt.trim(), content.trim())
        while (session.turns.size > MAX_TURNS || session.turns.sumOf { it.userPrompt.length + it.assistantContent.length } > MAX_HISTORY_CHARS) {
            session.turns.removeAt(0)
        }
        session.lastUsedAtMs = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun clear() {
        activeSession = null
    }

    @Synchronized
    fun hasActiveSession(): Boolean = current() != null

    @Synchronized
    private fun clearExpiredLocked() {
        val session = activeSession ?: return
        if (SystemClock.elapsedRealtime() - session.lastUsedAtMs > TTL_MS) {
            activeSession = null
        }
    }
}
