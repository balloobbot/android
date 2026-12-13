package io.homeassistant.companion.android.livecall

import java.io.IOException
import okio.BufferedSource

private const val RIFF_CHUNK_ID = "RIFF"
private const val WAVE_FORMAT_ID = "WAVE"
private const val FORMAT_CHUNK_ID = "fmt "
private const val DATA_CHUNK_ID = "data"
private const val CHUNK_ID_LENGTH = 4L
private const val WAVE_FORMAT_PCM = 1

/** Length of the fields of the format chunk that are read. */
private const val FORMAT_CHUNK_READ_LENGTH = 16L

/** Format of the PCM audio in a WAV stream. */
data class WavFormat(val sampleRate: Int, val channels: Int, val bitsPerSample: Int) {
    val bytesPerFrame: Int = channels * bitsPerSample / Byte.SIZE_BITS
}

/**
 * Reads the header of a WAV stream, up to the first byte of the audio.
 *
 * The size fields are not used: a stream without known length has no valid sizes.
 *
 * @throws IOException when the stream is not WAV with PCM audio, or ends in the header
 */
internal fun BufferedSource.readWavHeader(): WavFormat {
    val riffChunkId = readChunkId()
    skip(Int.SIZE_BYTES.toLong())
    if (riffChunkId != RIFF_CHUNK_ID || readChunkId() != WAVE_FORMAT_ID) throw IOException("Not a WAVE stream")

    var format: WavFormat? = null
    var chunkId = readChunkId()
    while (chunkId != DATA_CHUNK_ID) {
        val chunkSize = readIntLe().toLong() and 0xFFFFFFFFL
        if (chunkId == FORMAT_CHUNK_ID) format = readFormatChunk(chunkSize) else skip(chunkSize)
        chunkId = readChunkId()
    }
    skip(Int.SIZE_BYTES.toLong())
    return format ?: throw IOException("WAVE stream without format before the audio")
}

private fun BufferedSource.readChunkId(): String = readString(CHUNK_ID_LENGTH, Charsets.US_ASCII)

private fun BufferedSource.readFormatChunk(chunkSize: Long): WavFormat {
    if (chunkSize < FORMAT_CHUNK_READ_LENGTH) throw IOException("WAVE format chunk is too short")
    val audioFormat = readShortLe().toInt()
    val channels = readShortLe().toInt()
    val sampleRate = readIntLe()
    // Byte rate and block align follow from the other fields
    skip(Int.SIZE_BYTES.toLong() + Short.SIZE_BYTES)
    val bitsPerSample = readShortLe().toInt()
    skip(chunkSize - FORMAT_CHUNK_READ_LENGTH)
    if (audioFormat != WAVE_FORMAT_PCM || minOf(channels, sampleRate, bitsPerSample) <= 0) {
        throw IOException("WAVE format $audioFormat is not valid PCM audio")
    }
    return WavFormat(sampleRate = sampleRate, channels = channels, bitsPerSample = bitsPerSample)
}
