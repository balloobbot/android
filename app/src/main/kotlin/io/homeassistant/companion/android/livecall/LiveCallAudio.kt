package io.homeassistant.companion.android.livecall

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder.AudioSource
import android.media.audiofx.AcousticEchoCanceler
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.common.util.VoiceRecordingException
import io.homeassistant.companion.android.common.util.createVoiceAudioRecord
import io.homeassistant.companion.android.common.util.di.SuspendProvider
import io.homeassistant.companion.android.common.util.forEndlessStream
import java.io.IOException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import timber.log.Timber

/**
 * Audio that the player holds before it plays it. Audio in this buffer cannot be dropped when the
 * user interrupts Home Assistant, so it stays short.
 */
private val PLAYBACK_BUFFER = 100.milliseconds

/** Audio that is read from the stream at once. */
private val PLAYBACK_CHUNK = 20.milliseconds

/** The stream has silence when Home Assistant does not speak, so a longer wait is a lost connection. */
private val PLAYBACK_READ_TIMEOUT = 10.seconds

private const val PCM_16_BITS = 16

/**
 * Audio of a live call, on the voice call audio path of the device: the microphone has echo
 * cancellation, and the speech of Home Assistant plays as a voice call.
 */
class LiveCallAudio(
    private val context: Context,
    private val okHttpClientProvider: SuspendProvider<OkHttpClient>,
    private val ioDispatcher: CoroutineDispatcher,
) {
    @Inject
    internal constructor(
        @ApplicationContext context: Context,
        okHttpClientProvider: SuspendProvider<OkHttpClient>,
    ) : this(context, okHttpClientProvider, Dispatchers.IO)

    /**
     * Runs [block] with the device in the audio mode of a voice call, which the echo cancellation
     * needs.
     */
    suspend fun <T> withCallAudioMode(block: suspend () -> T): T {
        val audioManager = context.getSystemService<AudioManager>()
        audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
        try {
            return block()
        } finally {
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
    }

    /**
     * Records the microphone until the collector leaves, as chunks of 16 kHz mono PCM samples.
     * The recorder is released before the Flow ends.
     *
     * Fails with a [VoiceRecordingException] when the recording cannot start or breaks.
     */
    fun microphone(): Flow<ShortArray> = flow {
        val echoCanceler = AtomicReference<AcousticEchoCanceler?>()
        val recorderJob = Job(currentCoroutineContext().job)
        val recorder = VoiceAudioRecorder(
            audioRecordFactory = {
                createVoiceAudioRecord(AudioSource.VOICE_COMMUNICATION).also { audioRecord ->
                    echoCanceler.set(createEchoCanceler(audioRecord.audioSessionId))
                }
            },
            sharingScope = CoroutineScope(currentCoroutineContext() + recorderJob),
        )
        try {
            emitAll(recorder.audioData)
        } finally {
            withContext(NonCancellable) { recorderJob.cancelAndJoin() }
            echoCanceler.get()?.release()
        }
    }

    /**
     * Plays the endless WAV stream at [url] as a voice call. Returns when the server ended the
     * stream and its last audio was played.
     *
     * @throws IOException when the stream cannot be read or is not PCM audio that can be played
     */
    suspend fun play(url: URL) {
        val call = okHttpClientProvider().forEndlessStream(
            PLAYBACK_READ_TIMEOUT,
        ).newCall(Request.Builder().url(url).build())
        coroutineScope {
            // A blocked read only ends when the call is cancelled
            val cancelCall = launch {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            withContext(ioDispatcher) { call.playResponse() }
            cancelCall.cancel()
        }
    }

    private suspend fun Call.playResponse() {
        execute().use { response ->
            if (!response.isSuccessful) throw IOException("Audio stream failed with HTTP ${response.code}")
            val source = response.body.source()
            val format = source.readWavHeader()
            Timber.d("Playing live call audio as $format")
            val audioTrack = createAudioTrack(format)
            try {
                audioTrack.play()
                source.copyTo(audioTrack, format)
                // Releasing drops the audio that is still in the buffer of the player
                audioTrack.stop()
                delay(PLAYBACK_BUFFER * 2)
            } finally {
                audioTrack.release()
            }
        }
    }

    /** Writes whole frames of [format] to [audioTrack] until the stream ends. */
    private fun BufferedSource.copyTo(audioTrack: AudioTrack, format: WavFormat) {
        val frameSize = format.bytesPerFrame
        val chunk = ByteArray(format.bytesFor(PLAYBACK_CHUNK))
        while (request(frameSize.toLong())) {
            val available = minOf(buffer.size, chunk.size.toLong()).toInt()
            val length = read(chunk, 0, available - available % frameSize)
            val written = audioTrack.write(chunk, 0, length)
            if (written < 0) throw IOException("AudioTrack write error: $written")
        }
    }

    private fun createAudioTrack(format: WavFormat): AudioTrack {
        val channelMask = when (format.channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            else -> null
        }
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBufferSize = channelMask?.let { AudioTrack.getMinBufferSize(format.sampleRate, it, encoding) } ?: 0
        if (format.bitsPerSample != PCM_16_BITS || channelMask == null || minBufferSize <= 0) {
            throw IOException("Cannot play audio as $format")
        }
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(format.sampleRate)
                    .setChannelMask(channelMask)
                    .setEncoding(encoding)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBufferSize, format.bytesFor(PLAYBACK_BUFFER)))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}

/** Bytes of whole frames that hold [duration] of audio. */
private fun WavFormat.bytesFor(duration: Duration): Int = (sampleRate * (duration / 1.seconds)).toInt() * bytesPerFrame

private fun createEchoCanceler(audioSessionId: Int): AcousticEchoCanceler? {
    if (!AcousticEchoCanceler.isAvailable()) {
        Timber.d("No acoustic echo canceler, the voice communication source is the only echo cancellation")
        return null
    }
    return AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
}
