package ru.drdroid78.sberboom

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.drdroid78.sberboom.protocol.SpeakerCertificate

class SpeakerCertificateTest {
    @Test fun sha256UsesLowercaseHexWithoutSeparators() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SpeakerCertificate.fingerprint("abc".toByteArray(Charsets.UTF_8))
        )
    }
}
