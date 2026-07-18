package com.screenask.assistant.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePreparationGateTest {
    @Test
    fun firstPreparationOutcomeWins() {
        val gate = CapturePreparationGate()

        assertTrue(gate.resolve(CapturePreparationOutcome.READY))
        assertFalse(gate.resolve(CapturePreparationOutcome.TIMED_OUT))
        assertEquals(CapturePreparationOutcome.READY, gate.current())
    }

    @Test
    fun cancellationPreventsLateReadyCallback() {
        val gate = CapturePreparationGate()

        assertTrue(gate.resolve(CapturePreparationOutcome.CANCELLED))
        assertFalse(gate.resolve(CapturePreparationOutcome.READY))
        assertEquals(CapturePreparationOutcome.CANCELLED, gate.current())
    }

    @Test
    fun timeoutPreventsLateReadyCallback() {
        val gate = CapturePreparationGate()

        assertTrue(gate.resolve(CapturePreparationOutcome.TIMED_OUT))
        assertFalse(gate.resolve(CapturePreparationOutcome.READY))
        assertEquals(CapturePreparationOutcome.TIMED_OUT, gate.current())
    }
}
