package ru.drdroid78.sberboom
import org.junit.Assert.*
import org.junit.Test
import ru.drdroid78.sberboom.protocol.StarPtpClock

class StarPtpRttEstimateTest {
    private fun samples(clock: StarPtpClock, offset: Long, count: Int = 3) {
        repeat(count) { i ->
            val sent = 100_000L + i * 20_000L
            clock.onDelayRequest(i, sent)
            clock.onDelayResponse(i, sent + 500L - offset, sent + 1_000L)
        }
    }
    @Test fun noSyncStillAllowsMeasuredApproximateOffsetInTestMode() {
        val clock = StarPtpClock(allowRttEstimate = true)
        samples(clock, 20_000L)
        val estimate = clock.estimate(141_000L)!!
        assertTrue(estimate.approximate)
        assertEquals(20_000L, estimate.localMinusRemoteUs)
        assertEquals(500L, estimate.pathDelayUs)
        assertNull(clock.estimate(3_000_000L))
    }
    @Test fun ordinaryModeStillRequiresSync() {
        val clock = StarPtpClock()
        samples(clock, 20_000L)
        assertNull(clock.estimate(141_000L))
    }
    @Test fun inconsistentTimestampsDoNotProduceEstimate() {
        val clock = StarPtpClock(allowRttEstimate = true)
        repeat(3) { i ->
            val sent = 100_000L + i * 20_000L
            clock.onDelayRequest(i, sent)
            clock.onDelayResponse(i, 10_000L, sent + 1_000L)
        }
        assertNull(clock.estimate(141_000L))
    }
    @Test fun insufficientSamplesRejected() {
        val clock = StarPtpClock(allowRttEstimate = true)
        samples(clock, -20_000L, 2)
        assertNull(clock.estimate(121_000L))
    }
}
