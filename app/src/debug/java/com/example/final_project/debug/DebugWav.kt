package com.example.final_project.debug

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class DebugPcm(val sampleRate: Int, val pcm: ByteArray)

// Export recorded PCM unchanged as a standard mono PCM16 WAV file.
internal object DebugWav {
    fun write(output: OutputStream, capture: DebugPcm) {
        require(capture.sampleRate in listOf(16_000, 48_000) && capture.pcm.size % 2 == 0)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + capture.pcm.size)
        header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        header.putShort(1).putShort(1).putInt(capture.sampleRate)
        header.putInt(capture.sampleRate * 2).putShort(2).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(capture.pcm.size)
        output.write(header.array())
        output.write(capture.pcm)
    }

}
