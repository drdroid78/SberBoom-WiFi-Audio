package ru.drdroid78.sberboom.protocol

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Несколько StarPTP peer на одном локальном UDP/4391 socket.
 *
 * Прошивка и одиночный клиент используют фиксированный порт 4391, поэтому
 * несколько независимых [StarPtpPeer] нельзя поднять на одном телефоне.
 * Этот transport демультиплексирует датаграммы по source address и хранит
 * отдельные sequence/clock state для каждого динамика.
 */
class StarPtpPeerGroup(
    private val socket: DatagramSocket,
    peers: List<InetSocketAddress>,
    private val nowUs: () -> Long = { System.nanoTime() / 1000 },
    private val intervalUs: Long = 20_000,
    private val onError: (String) -> Unit = {}
) : Closeable {
    private class PeerState(val clock: StarPtpClock) {
        var nextSendUs = 0L
        var sequence = 0
    }

    private val states = ConcurrentHashMap<InetSocketAddress, PeerState>()
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private var worker: Thread? = null

    init {
        require(peers.isNotEmpty()) { "Нет StarPTP peer" }
        require(intervalUs in 20_000..1_000_000)
        require(socket.isBound && !socket.isClosed)
        socket.soTimeout = 20
        peers.forEach { peer ->
            require(!peer.isUnresolved) { "StarPTP peer не разрешён: $peer" }
            require(states.putIfAbsent(peer, PeerState(StarPtpClock())) == null) {
                "StarPTP peer повторяется: $peer"
            }
        }
    }

    fun estimate(peer: InetSocketAddress): StarPtpClock.Estimate? =
        states[peer]?.clock?.estimate(nowUs())

    fun start() {
        check(!closed.get() && started.compareAndSet(false, true))
        worker = Thread({ loop() }, "starptp-peer-group").apply { isDaemon = true; start() }
    }

    private fun send(type: StarPtpPacket.Type, peer: InetSocketAddress, sequence: Int, time: Long?) {
        val bytes = StarPtpPacket.encode(type, sequence, time)
        socket.send(DatagramPacket(bytes, bytes.size, peer))
    }

    private fun loop() {
        val buffer = ByteArray(64)
        try {
            while (!closed.get()) {
                val now = nowUs()
                states.forEach { (peer, state) ->
                    if (now >= state.nextSendUs) {
                        send(StarPtpPacket.Type.SYNC, peer, 0, now)
                        state.clock.onDelayRequest(state.sequence, nowUs())
                        send(StarPtpPacket.Type.DELAY_REQUEST, peer, state.sequence, null)
                        state.sequence = (state.sequence + 1) and 0xffff
                        state.nextSendUs = now + intervalUs
                    }
                }
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val received = nowUs()
                val peer = packet.socketAddress as? InetSocketAddress ?: continue
                val state = states[peer] ?: continue
                val message = StarPtpPacket.decode(
                    packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                ) ?: continue
                when (message.type) {
                    StarPtpPacket.Type.SYNC -> state.clock.onSync(message.micros!!, received)
                    StarPtpPacket.Type.DELAY_REQUEST ->
                        send(StarPtpPacket.Type.DELAY_RESPONSE, peer, message.sequence, received)
                    StarPtpPacket.Type.DELAY_RESPONSE ->
                        state.clock.onDelayResponse(message.sequence, message.micros!!, received)
                }
            }
        } catch (e: SocketException) {
            if (!closed.get()) onError(e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            if (!closed.get()) onError(e.message ?: e.javaClass.simpleName)
        } finally {
            closed.set(true)
            socket.close()
        }
    }

    override fun close() {
        closed.set(true)
        socket.close()
        if (Thread.currentThread() != worker) worker?.join(1_000)
    }
}
