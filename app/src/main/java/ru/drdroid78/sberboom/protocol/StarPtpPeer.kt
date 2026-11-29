package ru.drdroid78.sberboom.protocol

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Real UDP StarPTP transport for an explicitly selected peer. No multicast discovery,
 * device impersonation or authorization. Clock readiness must not be equated with audio playback.
 * Interoperability still requires an actual SberBoom test and session negotiation.
 */
class StarPtpPeer(
    private val socket: DatagramSocket,
    private val peer: InetSocketAddress,
    private val nowUs: () -> Long = { System.nanoTime() / 1000 },
    private val intervalUs: Long = 200_000,
    private val onError: (Exception) -> Unit = {},
    private val allowAlternateSourcePort: Boolean = false,
    private val onDiagnostic: (String) -> Unit = {},
    private val allowRttEstimate: Boolean = false
) : Closeable {
    init {
        require(!peer.isUnresolved && intervalUs in 20_000..1_000_000)
        require(socket.isBound && !socket.isClosed)
        socket.soTimeout = 20
    }
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val clock = StarPtpClock(allowRttEstimate = allowRttEstimate)
    private var worker: Thread? = null
    fun estimate(): StarPtpClock.Estimate? = clock.estimate(nowUs())

    fun start() {
        check(!closed.get() && started.compareAndSet(false, true))
        worker = Thread({ loop() }, "starptp-peer").apply { isDaemon = true; start() }
    }
    private fun send(type: StarPtpPacket.Type, sequence: Int, time: Long?, destination: InetSocketAddress = peer) {
        val bytes = StarPtpPacket.encode(type, sequence, time)
        socket.send(DatagramPacket(bytes, bytes.size, destination))
    }
    private fun loop() {
        var next = nowUs()
        var sequence = 0
        val buffer = ByteArray(64)
        var syncRx = 0L
        var reqRx = 0L
        var respRx = 0L
        var good = 0L
        var rejected = 0L
        var sent = 0L
        var lastPort = 0
        var reportAt = next + 1_000_000L
        fun report() = onDiagnostic("StarPTP: tx=$sent sync=$syncRx delayReq=$reqRx delayResp=$respRx samples=$good dropped=$rejected srcPort=$lastPort mode=${clock.estimate(nowUs())?.let { if (it.approximate) "RTT" else "Sync" } ?: "none"}")
        try {
            onDiagnostic("StarPTP socket local=${socket.localPort}, peer=${peer.port}")
            while (!closed.get()) {
                val now = nowUs()
                if (now >= reportAt) { report(); reportAt = now + 1_000_000L }
                if (now >= next) {
                    send(StarPtpPacket.Type.SYNC, 0, now)
                    clock.onDelayRequest(sequence, nowUs())
                    send(StarPtpPacket.Type.DELAY_REQUEST, sequence, null)
                    sent += 2
                    sequence = (sequence + 1) and 0xffff
                    next = now + intervalUs
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                val received = nowUs()
                if (packet.address != peer.address || (!allowAlternateSourcePort && packet.port != peer.port)) {
                    rejected++
                    continue
                }
                lastPort = packet.port
                val message = StarPtpPacket.decode(packet.data.copyOfRange(packet.offset, packet.offset + packet.length))
                if (message == null) { rejected++; continue }
                when (message.type) {
                    StarPtpPacket.Type.SYNC -> { syncRx++; clock.onSync(message.micros!!, received) }
                    StarPtpPacket.Type.DELAY_REQUEST -> {
                        reqRx++
                        send(StarPtpPacket.Type.DELAY_RESPONSE, message.sequence, received, InetSocketAddress(packet.address, packet.port))
                        sent++
                    }
                    StarPtpPacket.Type.DELAY_RESPONSE -> {
                        respRx++
                        if (clock.onDelayResponse(message.sequence, message.micros!!, received)) good++
                    }
                }
            }
        } catch (e: SocketException) { if (!closed.get()) onError(e) }
        catch (e: Exception) { if (!closed.get()) onError(e) }
        finally { report(); closed.set(true); socket.close() }
    }
    override fun close() {
        closed.set(true); socket.close()
        if (Thread.currentThread() != worker) worker?.join(1000)
    }
}
