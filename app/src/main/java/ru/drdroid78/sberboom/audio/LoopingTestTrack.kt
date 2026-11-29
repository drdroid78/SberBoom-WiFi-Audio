package ru.drdroid78.sberboom.audio

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.min

/** Original four-second melody. Local PCM only, no microphone, file picker, or external media. */
class LoopingTestTrack : PcmSource {
    override val description = "Встроенная мелодия (цикл)"
    private var pcm = ByteArray(0)
    private var cursor = 0
    override fun open() {
        val notes = doubleArrayOf(261.6256, 329.6276, 391.9954, 440.0, 391.9954, 329.6276, 293.6648, 261.6256)
        val noteFrames = 24_000
        pcm = ByteArray(notes.size * noteFrames * 4)
        var p = 0
        for (hz in notes) {
            for (i in 0 until noteFrames) {
                val env = min(1.0, min(i, noteFrames - 1 - i) / 240.0)
                val phase = 2.0 * PI * hz * i / 48_000.0
                val v = ((sin(phase) + 0.16 * sin(2 * phase)) * 0.10 * env * 32767).toInt()
                repeat(2) {
                    pcm[p++] = v.toByte()
                    pcm[p++] = (v shr 8).toByte()
                }
            }
        }
        cursor = 0
    }
    override fun read(out: ByteArray): Int {
        require(out.size % 4 == 0)
        check(pcm.isNotEmpty()) { "Track is not open" }
        var written = 0
        while (written < out.size) {
            val n = min(out.size - written, pcm.size - cursor)
            pcm.copyInto(out, written, cursor, cursor + n)
            written += n
            cursor = (cursor + n) % pcm.size
        }
        return written
    }
    override fun close() { pcm = ByteArray(0); cursor = 0 }
}
