package ru.drdroid78.sberboom

import org.junit.Test
import org.junit.Assert.*
import ru.drdroid78.sberboom.audio.LoopingTestTrack
import ru.drdroid78.sberboom.protocol.Protocol
import ru.drdroid78.sberboom.protocol.Tlv
import ru.drdroid78.sberboom.protocol.long

class LoopingTestTrackTest {
    @Test fun repeatsWithoutEof() {
        val s = LoopingTestTrack()
        s.open()
        val a = ByteArray(48_000 * 4 * 4)
        val b = ByteArray(a.size)
        assertEquals(a.size, s.read(a))
        assertEquals(b.size, s.read(b))
        assertTrue(a.any { it != 0.toByte() })
        assertArrayEquals(a, b)
        s.close()
    }
    @Test fun usesRealPinTokenTypeOnlyWhenExplicit() {
        val p = Protocol.starCommandEnvelope("id", byteArrayOf(1), "test-fixture", "test", "id", Protocol.TOKEN_TYPE_PIN)
        assertEquals(1L, Tlv.decode(p).long(Protocol.ENV_TOKEN_TYPE))
        val d = Protocol.starCommandEnvelope("id", byteArrayOf(1), "test-fixture", "test", "id")
        assertEquals(0L, Tlv.decode(d).long(Protocol.ENV_TOKEN_TYPE))
    }
}
