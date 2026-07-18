package com.screenask.assistant.network

import com.screenask.assistant.ai.AssistOperation
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SseAndTextTest {
    @Test fun parsesAnswerAndReasoningSeparately() {
        val delta = SsePayloadParser.extractDelta(
            JSONObject("""{"choices":[{"delta":{"content":"答案","reasoning_content":"内部推理"}}]}""")
        )
        assertEquals("答案", delta.content)
        assertEquals("内部推理", delta.reasoning)
    }

    @Test fun parsesStreamingFinishReason() {
        val delta = SsePayloadParser.extractDelta(
            JSONObject("""{"choices":[{"delta":{},"finish_reason":"length"}]}""")
        )
        assertEquals("length", delta.finishReason)
    }

    @Test fun compactorNormalizesWhitespaceAndDeduplicatesLines() {
        val result = OcrTextCompactor.compact("  第一行  \n第一行\n第   二行 ", AssistOperation.ASK)
        assertEquals("第一行\n第 二行", result)
    }

    @Test fun dnsAndTlsAreNeverRetried() {
        assertFalse(NetworkRetryPolicy.canRetry(java.net.UnknownHostException(), false, 1))
        assertFalse(NetworkRetryPolicy.canRetry(javax.net.ssl.SSLException("bad cert"), false, 1))
    }
}
