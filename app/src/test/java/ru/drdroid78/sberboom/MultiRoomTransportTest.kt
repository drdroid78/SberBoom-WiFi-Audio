package ru.drdroid78.sberboom

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.drdroid78.sberboom.audio.MultiRoomPlan
import ru.drdroid78.sberboom.audio.SpeakerTarget
import ru.drdroid78.sberboom.audio.UdpAudioFanout
import ru.drdroid78.sberboom.audio.UdpAudioSender
import ru.drdroid78.sberboom.audio.UdpPacket
import ru.drdroid78.sberboom.protocol.StarPtpPeer
import ru.drdroid78.sberboom.protocol.StarPtpPeerGroup
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList

class MultiRoomTransportTest {

    @Test
    fun multiRoomPlanRejectsDuplicateEndpointsAndAllocatesUniquePorts() {
        val targets = listOf(
            SpeakerTarget("192.0.2.10"),
            SpeakerTarget("192.0.2.11")
        )
        MultiRoomPlan.validate(targets)
        val ports = MultiRoomPlan.allocatePorts(MultiRoomPlan.MAX_TARGETS, Random(42))
        assertEquals(MultiRoomPlan.MAX_TARGETS, ports.toSet().size)
        assertTrue(ports.all { it in ru.drdroid78.sberboom.protocol.Protocol.UDP_PORT_MIN..ru.drdroid78.sberboom.protocol.Protocol.UDP_PORT_MAX })
        assertTrue(ports.all { it % 2 == 0 })
        try {
            MultiRoomPlan.validate(listOf(SpeakerTarget("192.0.2.10"), SpeakerTarget("192.0.2.10")))
            fail("duplicate endpoint accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun udpSenderRejectsInvalidDestinationPorts() {
        listOf(-1, 0, 65_536).forEach { port ->
            try {
                UdpAudioSender("127.0.0.1", port)
                fail("invalid UDP port accepted: $port")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun fanoutSendsIdenticalPacketsToTwoReceivers() {
        val loop = "127.0.0.1"
        val left = DatagramSocket(InetSocketAddress(loop, 0)).apply { soTimeout = 3_000 }
        val right = DatagramSocket(InetSocketAddress(loop, 0)).apply { soTimeout = 3_000 }
        val leftPort = left.localPort
        val rightPort = right.localPort
        assertTrue("left receiver was not bound", leftPort > 0)
        assertTrue("right receiver was not bound", rightPort > 0)
        val senders = listOf(
            UdpAudioSender(loop, leftPort),
            UdpAudioSender(loop, rightPort)
        )
        val fanout = UdpAudioFanout(senders)
        try {
            val opus = byteArrayOf((31 shl 3).toByte(), 1, 2, 3)
            fanout.sendOpus(opus)
            fanout.sendOpus(opus)
            val a = receive(left)
            val b = receive(right)
            val nextA = receive(left)
            val nextB = receive(right)
            assertArrayEquals(a, b)
            assertArrayEquals(nextA, nextB)
            assertEquals(0, UdpPacket.sequence(a))
            assertEquals(0L, UdpPacket.timestamp(a))
            assertEquals(1, UdpPacket.sequence(nextA))
            assertEquals(960L, UdpPacket.timestamp(nextA))
            assertEquals(4L, fanout.totalPacketsSent())
            assertEquals(2L * (opus.size + UdpPacket.HEADER_SIZE) * 2, fanout.totalBytesSent())
        } finally {
            fanout.close()
            left.close()
            right.close()
        }
    }

    @Test
    fun ptpGroupKeepsIndependentClockStateForTwoPeers() {
        val loop = "127.0.0.1"
        val groupSocket = DatagramSocket(InetSocketAddress(loop, 0))
        val left = DatagramSocket(InetSocketAddress(loop, 0))
        val right = DatagramSocket(InetSocketAddress(loop, 0))
        val errors = CopyOnWriteArrayList<String>()
        val leftAddress = InetSocketAddress(loop, left.localPort)
        val rightAddress = InetSocketAddress(loop, right.localPort)
        val groupAddress = InetSocketAddress(loop, groupSocket.localPort)
        val group = StarPtpPeerGroup(
            groupSocket,
            listOf(leftAddress, rightAddress),
            nowUs = { System.nanoTime() / 1_000 + 300_000 },
            intervalUs = 20_000,
            onError = errors::add
        )
        val leftPeer = StarPtpPeer(
            left,
            groupAddress,
            nowUs = { System.nanoTime() / 1_000 + 100_000 },
            intervalUs = 20_000,
            onError = { errors.add(it.message ?: "left") }
        )
        val rightPeer = StarPtpPeer(
            right,
            groupAddress,
            nowUs = { System.nanoTime() / 1_000 + 500_000 },
            intervalUs = 20_000,
            onError = { errors.add(it.message ?: "right") }
        )
        try {
            group.start()
            leftPeer.start()
            rightPeer.start()
            val deadline = System.nanoTime() + 5_000_000_000L
            while ((group.estimate(leftAddress) == null || group.estimate(rightAddress) == null) &&
                System.nanoTime() < deadline
            ) {
                Thread.sleep(25)
            }
            val leftEstimate = group.estimate(leftAddress)
            val rightEstimate = group.estimate(rightAddress)
            assertTrue("left estimate missing; errors=$errors", leftEstimate != null)
            assertTrue("right estimate missing; errors=$errors", rightEstimate != null)
            assertTrue(
                "left offset ${leftEstimate!!.localMinusRemoteUs}",
                kotlin.math.abs(leftEstimate.localMinusRemoteUs - 200_000) < 25_000
            )
            assertTrue(
                "right offset ${rightEstimate!!.localMinusRemoteUs}",
                kotlin.math.abs(rightEstimate.localMinusRemoteUs + 200_000) < 25_000
            )
            assertTrue("transport errors: $errors", errors.isEmpty())
        } finally {
            group.close()
            leftPeer.close()
            rightPeer.close()
        }
    }

    private fun receive(socket: DatagramSocket): ByteArray {
        val buffer = ByteArray(512)
        val packet = DatagramPacket(buffer, buffer.size)
        socket.receive(packet)
        return buffer.copyOfRange(packet.offset, packet.offset + packet.length)
    }
}
