package com.screenask.assistant.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureResultBusTest {
    @Test fun deliversOnlyTheMatchingCaptureRequest() {
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        CaptureResultBus.register(1001L) { first += it.exceptionOrNull()?.message.orEmpty() }
        CaptureResultBus.register(1002L) { second += it.exceptionOrNull()?.message.orEmpty() }

        CaptureResultBus.dispatch(1002L, Result.failure(IllegalStateException("second")))

        assertTrue(first.isEmpty())
        assertEquals(listOf("second"), second)
        CaptureResultBus.unregister(1001L)
    }
}
