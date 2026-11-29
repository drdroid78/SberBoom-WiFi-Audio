package ru.drdroid78.sberboom.protocol

/** Offset local minus remote and symmetric path delay, in microseconds.
 * Wire timestamps use CLOCK_MONOTONIC_RAW (Salute TV 0153ea44/0153f8e0).
 * The local clock is injected so tests and Android clock selection stay explicit.
 */
class StarPtpClock(private val maxAgeUs: Long = 2_000_000, private val minSamples: Int = 3, private val allowRttEstimate: Boolean = false) {
    init { require(maxAgeUs > 0 && minSamples in 1..9) }
    data class Estimate(val localMinusRemoteUs: Long, val pathDelayUs: Long, val samples: Int, val measuredAtUs: Long, val approximate: Boolean = false) {
        fun remoteToLocal(remoteUs: Long): Long = Math.addExact(remoteUs, localMinusRemoteUs)
    }
    private data class Sync(val delta: Long, val receivedUs: Long)
    private data class Pending(val sequence: Int, val sentUs: Long)
    private data class Sample(val offset: Long, val delay: Long, val measured: Long)
    private var sync: Sync? = null
    private val requests = LinkedHashMap<Int, Pending>()
    private val samples = java.util.ArrayDeque<Sample>()
    private val rttSamples = java.util.ArrayDeque<Sample>()

    @Synchronized fun onSync(remoteSentUs: Long, localReceivedUs: Long) {
        sync = try { Sync(Math.subtractExact(localReceivedUs, remoteSentUs), localReceivedUs) }
        catch (_: ArithmeticException) { null }
    }
    @Synchronized fun onDelayRequest(sequence: Int, localSentUs: Long) {
        require(sequence in 0..65535)
        requests.entries.removeAll { localSentUs - it.value.sentUs > maxAgeUs }
        if (requests.size >= 128) requests.remove(requests.keys.first())
        requests[sequence] = Pending(sequence, localSentUs)
    }
    @Synchronized fun onDelayResponse(sequence: Int, remoteReceivedUs: Long, localReceivedUs: Long): Boolean {
        val pending = requests.remove(sequence) ?: return false
        if (localReceivedUs < pending.sentUs || remoteReceivedUs <= 0L) return false
        val rtt = localReceivedUs - pending.sentUs
        if (rtt > maxAgeUs) return false
        // Single-speaker interoperability mode: the remote receive timestamp lies
        // between the local send and receive instants, after clock translation.
        // Midpoint is approximate, with worst-case one-sample error <= RTT/2
        // assuming the documented timestamp semantics and stable clocks.
        var approximateAdded = false
        if (allowRttEstimate && rtt <= 100_000L) {
            val candidate = try {
                Sample(Math.subtractExact(Math.addExact(pending.sentUs, rtt / 2), remoteReceivedUs),
                    rtt / 2, localReceivedUs)
            } catch (_: ArithmeticException) { null }
            if (candidate != null) {
                while (rttSamples.size >= 9) rttSamples.removeFirst()
                rttSamples.addLast(candidate)
                approximateAdded = true
            }
        }
        val forward = sync ?: return approximateAdded
        if (localReceivedUs < forward.receivedUs ||
            localReceivedUs - forward.receivedUs > maxAgeUs) return approximateAdded
        val sample = try {
            val reverse = Math.subtractExact(remoteReceivedUs, pending.sentUs)
            val roundTrip = Math.addExact(forward.delta, reverse)
            if (roundTrip < 0 || roundTrip > maxAgeUs) return approximateAdded
            Sample(Math.subtractExact(forward.delta, reverse) / 2, roundTrip / 2, localReceivedUs)
        } catch (_: ArithmeticException) { return approximateAdded }
        while (samples.size >= 9) samples.removeFirst()
        samples.addLast(sample)
        return true
    }
    @Synchronized fun estimate(nowUs: Long): Estimate? {
        val fresh = samples.filter { nowUs >= it.measured && nowUs - it.measured <= maxAgeUs }
        fun median(values: List<Long>) = values.sorted()[values.size / 2]
        if (fresh.size >= minSamples) {
            return Estimate(median(fresh.map { it.offset }), median(fresh.map { it.delay }), fresh.size, fresh.maxOf { it.measured })
        }
        if (!allowRttEstimate) return null
        val approximate = rttSamples.filter { nowUs >= it.measured && nowUs - it.measured <= maxAgeUs }
        if (approximate.size < maxOf(3, minSamples)) return null
        val best = approximate.sortedBy { it.delay }.take(maxOf(3, minSamples))
        // The offset uncertainty intervals must overlap. Reject inconsistent
        // clocks/timestamps rather than pretending that synchronization worked.
        val lower = best.maxOf { it.offset - it.delay - 1000L }
        val upper = best.minOf { it.offset + it.delay + 1000L }
        if (lower > upper) return null
        return Estimate(median(best.map { it.offset }).coerceIn(lower, upper),
            median(best.map { it.delay }), best.size, best.maxOf { it.measured }, approximate = true)
    }
}
