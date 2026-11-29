package ru.drdroid78.sberboom
import org.junit.Assert.*
import org.junit.Test
import ru.drdroid78.sberboom.protocol.*

class StarCommandReplyTest {
    @Test fun explicitRejectionWithoutBodyIsNotLost() {
        val response = Tlv.decode(Tlv.concat(Tlv.fieldVarint(1, 3), Tlv.fieldString(2, "request"), Tlv.fieldVarint(3, 5)))
        val ack = StreamReplyPolicy.parseAck(response, "request", 10)!!
        assertEquals(5L, ack.code)
        assertFalse(ack.accepted)
        assertNull(StreamReplyPolicy.parseAck(response, "other", 10))
        assertNull(StreamReplyPolicy.parseAck(response - 3, "request", 10))
    }
    @Test fun localSourceLayoutInTestCommand() {
        val audio = Tlv.decode(Protocol.starCommandAudioStart("m", "s", "u", "{}")).nested(160)!!
        assertArrayEquals(byteArrayOf(0x0a, 0x02, 0x22, 0x00), audio.bytes(1)!!)
    }
}
