package io.homeassistant.companion.android.livecall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** How long the call screen shows why the call ended before it closes. */
private val ENDED_SCREEN_DURATION = 2.seconds

private val STOP_TIMEOUT = 5.seconds

internal sealed interface LiveCallStatus {
    data object NoCall : LiveCallStatus
    data object Ringing : LiveCallStatus
    data object Connecting : LiveCallStatus
    data object InCall : LiveCallStatus
    data class Ended(val reason: LiveCallEndReason) : LiveCallStatus
}

/**
 * @property messages what was said in the call, oldest first, without messages that have no text
 */
internal data class LiveCallUiState(
    val status: LiveCallStatus,
    val messages: List<LiveCallTranscriptMessage> = emptyList(),
)

@HiltViewModel
internal class LiveCallViewModel @Inject constructor(private val manager: LiveCallManager) : ViewModel() {

    val uiState: StateFlow<LiveCallUiState> = manager.state
        .map { it.toUiState() }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT.inWholeMilliseconds),
            manager.state.value.toUiState(),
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
}

private fun LiveCallState.toUiState(): LiveCallUiState = when (this) {
    LiveCallState.Idle -> LiveCallUiState(LiveCallStatus.NoCall)
    LiveCallState.Ringing -> LiveCallUiState(LiveCallStatus.Ringing)
    LiveCallState.Connecting -> LiveCallUiState(LiveCallStatus.Connecting)
    is LiveCallState.InCall -> LiveCallUiState(LiveCallStatus.InCall, transcript.shownMessages())
    is LiveCallState.Ended -> LiveCallUiState(LiveCallStatus.Ended(reason), transcript.shownMessages())
}

private fun LiveCallTranscript.shownMessages(): List<LiveCallTranscriptMessage> =
    messages.filter { it.text.isNotBlank() }
