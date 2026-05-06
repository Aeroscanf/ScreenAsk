package com.screenask.assistant.settings

data class ModelConfig(
    val baseUrl: String,
    val model: String,
    val maskedApiKey: String,
    val configured: Boolean
)

