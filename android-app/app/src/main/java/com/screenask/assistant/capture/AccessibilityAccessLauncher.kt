package com.screenask.assistant.capture

import android.content.Context
import android.content.Intent
import android.provider.Settings

/** Opens Android's protected accessibility settings from the closest available system entry point. */
object AccessibilityAccessLauncher {
    fun createIntent(context: Context): Intent {
        val settingsIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (settingsIntent.resolveActivity(context.packageManager) != null) {
            settingsIntent
        } else {
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun open(context: Context): Boolean = runCatching {
        context.startActivity(createIntent(context))
        true
    }.getOrDefault(false)
}
