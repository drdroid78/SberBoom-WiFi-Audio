package ru.drdroid78.sberboom.audio

import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong

/**
 * Fan-out одного и того же Opus-пакета на несколько независимых UDP-сессий.
 * Каждый [UdpAudioSender] ведёт собственные sequence/timestamp с нуля, поэтому
 * все получатели видят идентичную нумерацию и временную шкалу.
 */
class UdpAudioFanout(
    private val senders: List<UdpAudioSender>,
    private val onError: (String) -> Unit = {}
) : Closeable {
    init {
        require(senders.isNotEmpty()) { "Нет UDP-получателей" }
    }

    val destinationPort: Int get() = senders.first().destinationPort
    private val sentPackets = AtomicLong()
    private val sentBytes = AtomicLong()

    val packetsSent: AtomicLong get() = sentPackets
    val bytesSent: AtomicLong get() = sentBytes

    fun localAddress(): String = senders.first().localAddress()

    @Synchronized
    fun sendOpus(opus: ByteArray) {
        if (opus.isEmpty()) return
        senders.forEach { sender -> sender.sendOpus(opus) }
        sentPackets.incrementAndGet()
        sentBytes.addAndGet(opus.size.toLong() + UdpPacket.HEADER_SIZE)
    }

    fun lastPacketAgeMs(nowMs: Long = System.currentTimeMillis()): Long =
        senders.maxOf { it.lastPacketAgeMs(nowMs) }

    /** Суммарная статистика всех адресатов для диагностики. */
    fun totalPacketsSent(): Long = senders.sumOf { it.packetsSent.get() }
    fun totalBytesSent(): Long = senders.sumOf { it.bytesSent.get() }

    override fun close() {
        senders.forEach { runCatching { it.close() } }
    }
}
