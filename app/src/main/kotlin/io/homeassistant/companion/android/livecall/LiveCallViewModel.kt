package io.homeassistant.companion.android.livecall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How long the call screen shows why the call ended before it closes. */
private val ENDED_SCREEN_DURATION = 2.seconds

private val STOP_TIMEOUT = 5.seconds

/** With this number of audio outputs, one of them the speaker, a toggle is enough to select one. */
private const val SPEAKER_TOGGLE_OUTPUTS = 2

internal sealed interface LiveCallStatus {
    data object NoCall : LiveCallStatus
    data object Ringing : LiveCallStatus
    data object Connecting : LiveCallStatus

    /** @property duration how long the call lasts, in whole seconds */
    data class InCall(val duration: Duration) : LiveCallStatus
    data class Ended(val reason: LiveCallEndReason) : LiveCallStatus
}

/** How the screen offers the audio outputs. It does what the phone app of Android does. */
internal sealed interface LiveCallOutputControl {
    /**
     * The speaker and at most one other output: one button switches the speaker on and off.
     *
     * @property enabled `false` when the device has no other output to switch to
     */
    data class SpeakerToggle(val speakerOn: Boolean, val enabled: Boolean) : LiveCallOutputControl

    /** More outputs, like Bluetooth: one button shows [current] and opens the list of [outputs]. */
    data class Picker(val current: LiveCallAudioOutput?, val outputs: List<LiveCallAudioOutput>) :
        LiveCallOutputControl
}

/**
 * @property messages what was said in the call, oldest first, without messages that have no text
 * @property caller who calls, `null` when the app had no call yet
 */
internal data class LiveCallUiState(
    val status: LiveCallStatus,
    val messages: List<LiveCallTranscriptMessage> = emptyList(),
    val muted: Boolean = false,
    val outputControl: LiveCallOutputControl = LiveCallOutputControl.SpeakerToggle(speakerOn = false, enabled = false),
    val caller: LiveCallCaller? = null,
)

@HiltViewModel
internal class LiveCallViewModel @Inject constructor(private val manager: LiveCallManager, clock: Clock) :
    ViewModel() {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val callDuration: Flow<Duration> = manager.state
        .map { (it as? LiveCallState.InCall)?.startedAt }
        .distinctUntilChanged()
        .flatMapLatest { startedAt ->
            if (startedAt == null) {
                flowOf(Duration.ZERO)
            } else {
                flow {
                    while (true) {
                        emit((clock.now() - startedAt).inWholeSeconds.seconds)
                        delay(1.seconds)
                    }
                }
            }
        }

    val uiState: StateFlow<LiveCallUiState> =
        combine(manager.state, manager.caller, manager.audioState, callDuration) { state, caller, audio, duration ->
            state.toUiState(audio, duration).copy(caller = caller)
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT.inWholeMilliseconds),
            manager.state.value.toUiState(manager.audioState.value, Duration.ZERO).copy(caller = manager.caller.value),
        )

    private val closeChannel = Channel<Unit>(Channel.BUFFERED)

    /** Emits when the screen has nothing to show anymore. */
    val closeEvents: Flow<Unit> = closeChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            manager.state.collectLatest { state ->
                when (state) {
                    LiveCallState.Idle -> closeChannel.send(Unit)

                    is LiveCallState.Ended -> {
                        delay(ENDED_SCREEN_DURATION)
                        closeChannel.send(Unit)
                    }

                    LiveCallState.Ringing,
                    LiveCallState.Connecting,
                    is LiveCallState.InCall,
                    -> Unit
                }
            }
        }
    }

    fun answer() = manager.answer()

    fun hangUp() = manager.hangUp()

    fun toggleMute() = manager.setMuted(!manager.audioState.value.muted)

    /** Moves the audio to the speaker, or from the speaker to the other output. */
    fun toggleSpeaker() {
        val audio = manager.audioState.value
        val speakerOn = audio.output.isSpeaker()
        audio.outputs.firstOrNull { it.isSpeaker() != speakerOn }?.let(manager::selectAudioOutput)
    }

    fun selectAudioOutput(output: LiveCallAudioOutput) = manager.selectAudioOutput(output)
}

private fun LiveCallAudioOutput?.isSpeaker(): Boolean = this?.type == LiveCallAudioOutputType.Speaker

private fun LiveCallState.toUiState(audio: LiveCallAudioState, duration: Duration): LiveCallUiState {
    val (status, transcript) = when (this) {
        LiveCallState.Idle -> LiveCallStatus.NoCall to null
        LiveCallState.Ringing -> LiveCallStatus.Ringing to null
        LiveCallState.Connecting -> LiveCallStatus.Connecting to null
        is LiveCallState.InCall -> LiveCallStatus.InCall(duration) to transcript
        is LiveCallState.Ended -> LiveCallStatus.Ended(reason) to transcript
    }
    return LiveCallUiState(
        status = status,
        messages = transcript?.shownMessages().orEmpty(),
        muted = audio.muted,
        outputControl = audio.toOutputControl(),
    )
}

private fun LiveCallAudioState.toOutputControl(): LiveCallOutputControl = if (outputs.size > SPEAKER_TOGGLE_OUTPUTS) {
    LiveCallOutputControl.Picker(current = output, outputs = outputs)
} else {
    LiveCallOutputControl.SpeakerToggle(
        speakerOn = output.isSpeaker(),
        enabled = outputs.size == SPEAKER_TOGGLE_OUTPUTS && outputs.any { it.isSpeaker() },
    )
}

private fun LiveCallTranscript.shownMessages(): List<LiveCallTranscriptMessage> =
    messages.filter { it.text.isNotBlank() }
