package io.homeassistant.companion.android.livecall

import java.io.IOException
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Header of the audio stream of a live run, as the server sends it: the sizes are not valid. */
private const val LIVE_STREAM_HEADER =
    "52494646ffffffff57415645666d74201000000001000100c05d000080bb00000200100064617461ffffffff"

class WavFormatTest {

    @Test
    fun `Given the header of a live stream When reading it Then the format is read and the audio follows`() {
        val source = Buffer().write(LIVE_STREAM_HEADER.decodeHex()).writeByte(0x2A)

        val format = source.readWavHeader()

        assertEquals(WavFormat(sampleRate = 24000, channels = 1, bitsPerSample = 16), format)
        assertEquals(2, format.bytesPerFrame)
        assertEquals(0x2A, source.readByte().toInt())
    }

    @Test
    fun `Given a stereo header with a chunk before the audio When reading it Then the chunk is skipped`() {
        val header = "52494646ffffffff57415645" +
            // Format chunk: PCM, 2 channels, 44100 Hz, 16 bit
            "666d7420" + "10000000" + "0100" + "0200" + "44ac0000" + "10b10200" + "0400" + "1000" +
            // LIST chunk of 4 bytes
            "4c495354" + "04000000" + "494e464f" +
            "64617461ffffffff"
        val source = Buffer().write(header.decodeHex()).writeByte(0x2A)

        val format = source.readWavHeader()

        assertEquals(WavFormat(sampleRate = 44100, channels = 2, bitsPerSample = 16), format)
        assertEquals(4, format.bytesPerFrame)
        assertEquals(0x2A, source.readByte().toInt())
    }

    @Test
    fun `Given a stream that is not RIFF When reading the header Then it fails`() {
        val source = Buffer().writeUtf8("ID3 not a wave file, but long enough to read")

        assertThrows(IOException::class.java) { source.readWavHeader() }
    }

    @Test
    fun `Given audio that is not PCM When reading the header Then it fails`() {
        // Format 3 is IEEE float
        val source = Buffer().write(LIVE_STREAM_HEADER.replaceRange(40, 44, "0300").decodeHex())

        assertThrows(IOException::class.java) { source.readWavHeader() }
    }

    @Test
    fun `Given a stream that ends in the header When reading it Then it fails`() {
        val source = Buffer().write(LIVE_STREAM_HEADER.take(40).decodeHex())

        assertThrows(IOException::class.java) { source.readWavHeader() }
    }
}
