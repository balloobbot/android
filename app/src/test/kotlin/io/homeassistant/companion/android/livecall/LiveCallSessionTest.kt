package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StreamTtsOutputResponse
import io.homeassistant.companion.android.common.util.VOICE_SAMPLE_RATE
import io.homeassistant.companion.android.common.util.VoiceRecordingException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.net.URL
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private const val SERVER_ID = 1
private const val BINARY_HANDLER_ID = 7
private const val AUDIO_PATH = "/api/assist_pipeline/live_audio/token.wav"

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCallSessionTest {

    private val request = LiveCallRequest(serverId = SERVER_ID, pipelineId = "conversation.live", startMessage = "Hi")
    private val serverManager: ServerManager = mockk()
    private val repository: WebSocketRepository = mockk()
    private val audio: LiveCallAudio = mockk()
    private val events = Channel<AssistPipelineEvent>(Channel.UNLIMITED)
    private val hangUp = CompletableDeferred<Unit>()
    private val deltas = mutableListOf<AssistChatLogDelta>()
    private var started = false
    private var microphoneOpen = false
    private var muted = false

    private val session = LiveCallSession(serverManager, audio)

    @BeforeEach
    fun setUp() {
        coEvery { serverManager.webSocketRepository(SERVER_ID) } returns repository
        coEvery { serverManager.connectionStateProvider(SERVER_ID) } returns mockk {
            every { urlFlow() } returns flowOf(UrlState.HasUrl(URL("http://ha.local:8123")))
        }
        coEvery {
            repository.runAssistPipelineForLiveSession(
                sampleRate = VOICE_SAMPLE_RATE,
                pipelineId = "conversation.live",
                startMessage = "Hi",
                timeout = 1.hours,
            )
        } returns events.receiveAsFlow()
        coEvery { repository.sendVoiceData(any(), any()) } returns true
        coEvery { audio.withCallAudioMode<Unit>(any()) } coAnswers { firstArg<suspend () -> Unit>().invoke() }
        every { audio.microphone() } returns flow {
            microphoneOpen = true
            try {
                emit(shortArrayOf(1, 0x0203))
                awaitCancellation()
            } finally {
                microphoneOpen = false
            }
        }
        coEvery { audio.play(any()) } coAnswers { awaitCancellation() }
    }

    private fun TestScope.runSession(): Deferred<LiveCallEndReason> = async {
        session.run(
            request = request,
            hangUp = hangUp,
            isMuted = { muted },
            onStarted = { started = true },
            onChatLogDelta = { deltas += it },
        )
    }

    private fun sendRunStart() {
        events.trySend(
            AssistPipelineEvent(
                AssistPipelineEventType.RUN_START,
                AssistPipelineRunStart(
                    pipeline = "conversation.live",
                    language = "en",
                    runnerData = mapOf("stt_binary_handler_id" to BINARY_HANDLER_ID, "timeout" to 3600),
                    ttsOutput = StreamTtsOutputResponse(mimeType = "audio/x-wav", url = AUDIO_PATH, streamResponse = true),
                    live = true,
                ),
            ),
        )
    }

    private fun sendRunEnd(reason: String) {
        events.trySend(AssistPipelineEvent(AssistPipelineEventType.RUN_END, AssistPipelineRunEnd(reason)))
    }

    @Test
    fun `Given a live run When it starts Then the microphone goes to its binary handler and its audio plays`() = runTest {
        val result = runSession()
        runCurrent()
        assertFalse(started)

        sendRunStart()
        runCurrent()

        assertTrue(started)
        coVerify { audio.play(URL("http://ha.local:8123$AUDIO_PATH")) }
        // 16 bit little endian samples
        coVerify { repository.sendVoiceData(BINARY_HANDLER_ID, byteArrayOf(1, 0, 3, 2)) }
        assertFalse(result.isCompleted)
        result.cancel()
    }

    @Test
    fun `Given a muted call When the microphone gives audio Then silence of the same length goes to the server`() = runTest {
        muted = true
        val result = runSession()

        sendRunStart()
        runCurrent()

        coVerify(exactly = 1) { repository.sendVoiceData(BINARY_HANDLER_ID, byteArrayOf(0, 0, 0, 0)) }
        coVerify(exactly = 0) { repository.sendVoiceData(BINARY_HANDLER_ID, byteArrayOf(1, 0, 3, 2)) }
        result.cancel()
    }

    @Test
    fun `Given a started run When the run ends Then the microphone stops while the last speech plays`() = runTest {
        val result = runSession()
        sendRunStart()
        runCurrent()
        assertTrue(microphoneOpen)

        sendRunEnd("hang_up")
        runCurrent()

        assertFalse(microphoneOpen)
        assertFalse(result.isCompleted)
        result.cancel()
    }

    @Test
    fun `Given a started run When Home Assistant hangs up Then the session ends and the audio is released`() = runTest {
        val result = runSession()
        sendRunStart()
        runCurrent()

        sendRunEnd("hang_up")

        assertEquals(LiveCallEndReason.HungUpByHomeAssistant, result.await())
        assertFalse(microphoneOpen)
    }

    @ParameterizedTest
    @ValueSource(strings = ["silence", "a_reason_of_a_newer_server"])
    fun `Given a started run When Home Assistant ends it for another reason Then the session ends as a hang up`(
        reason: String,
    ) = runTest {
        val result = runSession()
        sendRunStart()
        runCurrent()

        sendRunEnd(reason)

        assertEquals(LiveCallEndReason.HungUpByHomeAssistant, result.await())
        assertFalse(microphoneOpen)
    }

    @Test
    fun `Given a started run When the user hangs up Then the audio closes with an empty chunk and the run ends`() = runTest {
        coEvery { repository.sendVoiceData(BINARY_HANDLER_ID, match { it.isEmpty() }) } coAnswers {
            // The microphone stopped before the audio of the user is closed
            assertFalse(microphoneOpen)
            sendRunEnd("closed")
            true
        }
        val result = runSession()
        sendRunStart()
        runCurrent()

        hangUp.complete(Unit)

        assertEquals(LiveCallEndReason.HungUpByUser, result.await())
        coVerify(exactly = 1) { repository.sendVoiceData(BINARY_HANDLER_ID, match { it.isEmpty() }) }
    }

    @Test
    fun `Given a server that does not end the run When the user hangs up Then the session still ends`() = runTest {
        val result = runSession()
        sendRunStart()
        runCurrent()

        hangUp.complete(Unit)
        advanceUntilIdle()

        assertEquals(LiveCallEndReason.HungUpByUser, result.await())
    }

    @Test
    fun `Given a run that did not start When the user hangs up Then the session ends without audio`() = runTest {
        val result = runSession()
        runCurrent()

        hangUp.complete(Unit)

        assertEquals(LiveCallEndReason.HungUpByUser, result.await())
        coVerify(exactly = 0) { repository.sendVoiceData(any(), any()) }
        assertFalse(started)
    }

    @Test
    fun `Given a started run When the events end without run-end Then the connection is lost`() = runTest {
        val result = runSession()
        sendRunStart()
        runCurrent()

        events.close()

        assertEquals(LiveCallEndReason.ConnectionLost, result.await())
        assertFalse(microphoneOpen)
    }

    @Test
    fun `Given a started run When the server reports an error Then the session ends with its message`() = runTest {
        val result = runSession()
        sendRunStart()
        events.trySend(
            AssistPipelineEvent(AssistPipelineEventType.ERROR, AssistPipelineError("timeout", "Timeout running pipeline")),
        )
        sendRunEnd("error")

        assertEquals(LiveCallEndReason.Error("Timeout running pipeline"), result.await())
    }

    @Test
    fun `Given a started run When chat log deltas arrive Then they are reported in order`() = runTest {
        val result = runSession()
        sendRunStart()
        val first = AssistChatLogDelta(role = "assistant", content = "Hel")
        val second = AssistChatLogDelta(content = "lo")
        events.trySend(AssistPipelineEvent(AssistPipelineEventType.CHAT_LOG_DELTA, AssistPipelineChatLogDelta(first)))
        events.trySend(AssistPipelineEvent(AssistPipelineEventType.CHAT_LOG_DELTA, AssistPipelineChatLogDelta(second)))
        runCurrent()

        assertEquals(listOf(first, second), deltas)
        result.cancel()
    }

    @Test
    fun `Given a started run When its audio cannot be played Then the session ends with an error`() = runTest {
        coEvery { audio.play(any()) } throws IOException("Not a RIFF stream")
        val result = runSession()
        sendRunStart()

        assertEquals(LiveCallEndReason.Error("Not a RIFF stream"), result.await())
        assertFalse(microphoneOpen)
    }

    @Test
    fun `Given a started run When the microphone fails Then the session ends with an error`() = runTest {
        every { audio.microphone() } returns flow { throw VoiceRecordingException("AudioRecord failed to initialize") }
        val result = runSession()
        sendRunStart()

        assertEquals(LiveCallEndReason.Error("AudioRecord failed to initialize"), result.await())
    }

    @Test
    fun `Given a run that starts without audio stream When it starts Then the session ends with an error`() = runTest {
        val result = runSession()
        events.trySend(
            AssistPipelineEvent(
                AssistPipelineEventType.RUN_START,
                AssistPipelineRunStart(pipeline = "conversation.live", language = "en", runnerData = emptyMap()),
            ),
        )

        assertEquals(LiveCallEndReason.Error(null), result.await())
        assertFalse(started)
    }
}
