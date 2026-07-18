package com.screenask.assistant

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import com.screenask.assistant.overlay.AssistSessionStore
import com.screenask.assistant.ui.ScreenAskUi

class ScreenAskApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ScreenAskUi.install(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ScreenAskUi.install(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            AssistSessionStore.clear()
        }
    }
}
