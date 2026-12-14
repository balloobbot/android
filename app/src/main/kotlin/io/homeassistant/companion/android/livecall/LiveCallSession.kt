package io.homeassistant.companion.android.livecall

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.firstUrlOrNull
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunEndReason
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.util.VOICE_SAMPLE_RATE
import io.homeassistant.companion.android.common.util.VoiceRecordingException
import io.homeassistant.companion.android.common.util.toAudioBytes
import io.homeassistant.companion.android.util.UrlUtil
import java.io.IOException
import java.net.URL
import javax.inject.Inject
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * How long the server lets the live run last. Without it the server ends a run after 5 minutes,
 * which is its limit for a run that is one question and one answer.
 */
private val RUN_TIMEOUT = 1.hours

/** How long the server gets to end the run after the user hung up. */
private val HANG_UP_TIMEOUT = 2.seconds

/** How long the last speech of Home Assistant gets to play after the run ended. */
private val LAST_SPEECH_TIMEOUT = 2.seconds

private const val RUNNER_DATA_BINARY_HANDLER_ID = "stt_binary_handler_id"

/**
 * One live run of an Assist pipeline: the microphone goes to the server, and the speech of the
 * conversation entity plays, until one side ends the run.
 */
class LiveCallSession @Inject constructor(private val serverManager: ServerManager, private val audio: LiveCallAudio) {

    /**
     * Holds a live run for [request] until Home Assistant ends it, the user hangs up, or it fails.
     * The run and the audio of the device are released when this returns or is cancelled.
     *
     * @param hangUp completes when the user hangs up
     * @param isMuted whether Home Assistant must get silence instead of the microphone now
     * @param onStarted called when the run started and the audio is open in both directions
     * @param onChatLogDelta called for each part of the chat log, in order
     * @return why the run ended
     */
    suspend fun run(
        request: LiveCallRequest,
        hangUp: Job,
        isMuted: () -> Boolean,
        onStarted: () -> Unit,
        onChatLogDelta: (AssistChatLogDelta) -> Unit,
    ): LiveCallEndReason = coroutineScope {
        val ended = CompletableDeferred<LiveCallEndReason>()
        val started = CompletableDeferred<StartedRun>()
        val repository = serverManager.webSocketRepository(request.serverId)

        launch {
            var error: AssistPipelineError? = null
            var run: StartedRun? = null
            repository.runAssistPipelineForLiveSession(
                sampleRate = VOICE_SAMPLE_RATE,
                pipelineId = request.pipelineId,
                startMessage = request.startMessage,
                timeout = RUN_TIMEOUT,
            ).collect { event ->
                when (val data = event.data) {
                    is AssistPipelineRunStart -> startAudio(request, repository, data, isMuted, ended)?.let {
                        run = it
                        started.complete(it)
                        onStarted()
                    }

                    is AssistPipelineChatLogDelta -> onChatLogDelta(data.delta)

                    is AssistPipelineError -> error = data

                    else -> if (event.type == AssistPipelineEventType.RUN_END) {
                        // The server takes no audio of the user after the run
                        run?.microphoneEnd?.complete()
                        // The server ends the audio stream with the run: let the last speech play
                        withTimeoutOrNull(LAST_SPEECH_TIMEOUT) { run?.audio?.join() }
                        ended.complete(event.endReason(error))
                    }
                }
            }
            // Without run-end: the run could not start, or the connection was lost
            ended.complete(LiveCallEndReason.ConnectionLost)
        }
        launch {
            hangUp.join()
            if (started.isCompleted) {
                val run = started.getCompleted()
                run.audio.cancelAndJoin()
                // An empty chunk ends the audio of the user, the server then ends the run
                repository.sendVoiceData(run.binaryHandlerId, ByteArray(0))
                withTimeoutOrNull(HANG_UP_TIMEOUT) { ended.await() }
            }
            ended.complete(LiveCallEndReason.HungUpByUser)
        }

        val reason = ended.await()
        // Leaving the events also cancels a run that the server did not end
        coroutineContext.cancelChildren()
        reason
    }

    /**
     * Opens the audio of a started run in both directions.
     *
     * @return the started run, or `null` when the server did not give what the audio needs. The
     * run then ends through [ended].
     */
    private suspend fun CoroutineScope.startAudio(
        request: LiveCallRequest,
        repository: WebSocketRepository,
        runStart: AssistPipelineRunStart,
        isMuted: () -> Boolean,
        ended: CompletableDeferred<LiveCallEndReason>,
    ): StartedRun? {
        val binaryHandlerId = (runStart.runnerData[RUNNER_DATA_BINARY_HANDLER_ID] as? Number)?.toInt()
        val audioUrl = runStart.ttsOutput?.url?.let { path ->
            val baseUrl = serverManager.connectionStateProvider(request.serverId).urlFlow().firstUrlOrNull()
            UrlUtil.handle(baseUrl, path)
        }
        if (binaryHandlerId == null || audioUrl == null) {
            Timber.e("Live run started without binary handler or audio URL")
            ended.complete(LiveCallEndReason.Error(message = null))
            return null
        }
        val microphoneEnd = Job()
        val audioJob = launch {
            try {
                streamAudio(repository, binaryHandlerId, audioUrl, isMuted, microphoneEnd)
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                Timber.e(e, "Failed to play the audio of the live run")
                ended.complete(LiveCallEndReason.Error(e.message))
            } catch (e: VoiceRecordingException) {
                currentCoroutineContext().ensureActive()
                Timber.e(e, "Failed to record the microphone for the live run")
                ended.complete(LiveCallEndReason.Error(e.message))
            }
        }
        return StartedRun(binaryHandlerId, audioJob, microphoneEnd)
    }

    /**
     * Sends the microphone to the server until [microphoneEnd] completes, and plays the speech of
     * the run until the server ends the audio stream.
     */
    private suspend fun streamAudio(
        repository: WebSocketRepository,
        binaryHandlerId: Int,
        audioUrl: URL,
        isMuted: () -> Boolean,
        microphoneEnd: Job,
    ) {
        audio.withCallAudioMode {
            coroutineScope {
                val microphone = launch {
                    audio.microphone().collect { samples ->
                        // The server finds the turns of the user from the audio: a muted call sends
                        // silence, because audio that stops in a sentence leaves the turn open
                        val data = if (isMuted()) ByteArray(samples.size * Short.SIZE_BYTES) else samples.toAudioBytes()
                        repository.sendVoiceData(binaryHandlerId, data)
                    }
                }
                launch {
                    microphoneEnd.join()
                    microphone.cancel()
                }
                audio.play(audioUrl)
                coroutineContext.cancelChildren()
            }
        }
    }
}

/**
 * @property binaryHandlerId the first byte of each WebSocket binary message with audio of the user
 * @property audio the job that streams the audio in both directions
 * @property microphoneEnd complete it to stop the audio of the user while the speech still plays
 */
private data class StartedRun(val binaryHandlerId: Int, val audio: Job, val microphoneEnd: CompletableJob)

private fun AssistPipelineEvent.endReason(error: AssistPipelineError?): LiveCallEndReason =
    when ((data as? AssistPipelineRunEnd)?.reason) {
        AssistPipelineRunEndReason.ERROR -> LiveCallEndReason.Error(error?.message)

        AssistPipelineRunEndReason.CLOSED -> LiveCallEndReason.HungUpByUser

        // Home Assistant ended the run. A newer server can have more reasons for that than
        // AssistPipelineRunEndReason lists.
        else -> LiveCallEndReason.HungUpByHomeAssistant
    }
