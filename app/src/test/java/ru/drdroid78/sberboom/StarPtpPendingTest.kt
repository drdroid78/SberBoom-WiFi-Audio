package ru.drdroid78.sberboom
import org.junit.Assert.*
import org.junit.Test
import ru.drdroid78.sberboom.protocol.StarPtpClock
class StarPtpPendingTest {
    @Test fun delayedResponsesAreCorrelatedBySequence() {
        val clock = StarPtpClock(minSamples = 1)
        clock.onSync(100_000L, 100_100L)
        clock.onDelayRequest(1, 100_200L)
        clock.onDelayRequest(2, 120_200L)
        assertTrue(clock.onDelayResponse(1, 100_300L, 125_000L))
        assertTrue(clock.onDelayResponse(2, 120_300L, 125_100L))
        assertEquals(2, clock.estimate(125_200L)!!.samples)
        assertFalse(clock.onDelayResponse(1, 100_300L, 125_300L))
    }
}
