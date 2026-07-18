package com.screenask.assistant

import android.app.Application
import android.content.ComponentCallbacks2
import com.screenask.assistant.overlay.AssistSessionStore

class ScreenAskApp : Application() {
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            AssistSessionStore.clear()
        }
    }
}
