package com.screenask.assistant.overlay

sealed interface AssistUiState {
    data object Idle : AssistUiState
    data class Capturing(val message: String = "正在截取当前屏幕...") : AssistUiState
    data class Recognizing(val message: String = "正在识别屏幕文字...") : AssistUiState
    data class Thinking(val message: String = "模型正在思考...") : AssistUiState
    data class SelectingRegion(val message: String = "请选择要分析的区域") : AssistUiState
    data class Streaming(val message: String, val content: String = "") : AssistUiState
    data class Success(val content: String) : AssistUiState
    data class Error(val message: String, val content: String = "") : AssistUiState
    data class Cancelled(val message: String = "已停止本次操作") : AssistUiState
}
