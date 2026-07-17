package com.screenask.assistant.data

import com.screenask.assistant.ocr.OcrResult

object LastOcrStore {
    @Volatile
    var result: OcrResult? = null
}
