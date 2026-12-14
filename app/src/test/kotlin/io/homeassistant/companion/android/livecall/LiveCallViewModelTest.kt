package io.homeassistant.companion.android.livecall

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private val earpiece = LiveCallAudioOutput("1", LiveCallAudioOutputType.Earpiece, "Earpiece")
private val speaker = LiveCallAudioOutput("2", LiveCallAudioOutputType.Speaker, "Speaker")
private val headset = LiveCallAudioOutput("3", LiveCallAudioOutputType.Bluetooth, "Pixel Buds")

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class LiveCallViewModelTest {

    private val state = MutableStateFlow<LiveCallState>(LiveCallState.Ringing)
    private val audioState = MutableStateFlow(LiveCallAudioState())
    private val caller = MutableStateFlow<LiveCallCaller?>(null)
    private val manager: LiveCallManager = mockk(relaxed = true) {
        every { state } returns this@LiveCallViewModelTest.state
        every { caller } returns this@LiveCallViewModelTest.caller
        every { audioState } returns this@LiveCallViewModelTest.audioState
    }
    private val clock = FakeClock()

    @Test
    fun `Given a call When its state changes Then the screen shows the status and the messages with text`() = runTest {
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.uiState.test {
            assertEquals(LiveCallUiState(LiveCallStatus.Ringing), awaitItem())

            state.value = LiveCallState.Connecting
            assertEquals(LiveCallUiState(LiveCallStatus.Connecting), awaitItem())

            val transcript = LiveCallTranscript() +
                AssistChatLogDelta(role = "assistant", content = "Hello") +
                AssistChatLogDelta(role = "user")
            state.value = LiveCallState.InCall(clock.currentInstant, transcript)
            val messages = listOf(LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "Hello"))
            assertEquals(LiveCallUiState(LiveCallStatus.InCall(Duration.ZERO), messages), awaitItem())

            // The duration follows the clock, once a second
            clock.currentInstant += 1.seconds
            assertEquals(LiveCallUiState(LiveCallStatus.InCall(1.seconds), messages), awaitItem())

            state.value = LiveCallState.Ended(LiveCallEndReason.HungUpByHomeAssistant, transcript)
            assertEquals(
                LiveCallUiState(LiveCallStatus.Ended(LiveCallEndReason.HungUpByHomeAssistant), messages),
                awaitItem(),
            )
        }
    }

    @Test
    fun `Given a call from a named assistant When the screen shows it Then it has the caller`() = runTest {
        val agent = LiveCallCaller(name = "Agent Smith", location = "Home")
        caller.value = agent
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.uiState.test {
            assertEquals(LiveCallUiState(LiveCallStatus.Ringing, caller = agent), awaitItem())
        }
    }

    @Test
    fun `Given the speaker and one other output When the user toggles the speaker Then the audio moves there and back`() = runTest {
        audioState.value = LiveCallAudioState(outputs = listOf(earpiece, speaker), output = earpiece)
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.uiState.test {
            assertEquals(LiveCallOutputControl.SpeakerToggle(speakerOn = false, enabled = true), awaitItem().outputControl)

            viewModel.toggleSpeaker()
            verify(exactly = 1) { manager.selectAudioOutput(speaker) }

            audioState.value = audioState.value.copy(output = speaker)
            assertEquals(LiveCallOutputControl.SpeakerToggle(speakerOn = true, enabled = true), awaitItem().outputControl)

            viewModel.toggleSpeaker()
            verify(exactly = 1) { manager.selectAudioOutput(earpiece) }
        }
    }

    @Test
    fun `Given only a speaker When the screen shows Then the speaker toggle is on and cannot change`() = runTest {
        audioState.value = LiveCallAudioState(outputs = listOf(speaker), output = speaker)
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.uiState.test {
            assertEquals(LiveCallOutputControl.SpeakerToggle(speakerOn = true, enabled = false), awaitItem().outputControl)
        }
        viewModel.toggleSpeaker()
        verify(exactly = 0) { manager.selectAudioOutput(any()) }
    }

    @Test
    fun `Given a Bluetooth output When the screen shows Then the user picks from all outputs`() = runTest {
        val outputs = listOf(earpiece, speaker, headset)
        audioState.value = LiveCallAudioState(outputs = outputs, output = headset)
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.uiState.test {
            assertEquals(LiveCallOutputControl.Picker(current = headset, outputs = outputs), awaitItem().outputControl)
        }
        viewModel.selectAudioOutput(speaker)
        verify(exactly = 1) { manager.selectAudioOutput(speaker) }
    }

    @Test
    fun `Given a call When the user toggles mute Then the manager gets the opposite of the mute state`() = runTest {
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.toggleMute()
        verify(exactly = 1) { manager.setMuted(true) }

        audioState.value = LiveCallAudioState(muted = true)
        viewModel.toggleMute()
        verify(exactly = 1) { manager.setMuted(false) }
    }

    @Test
    fun `Given a call that ended When the end was shown Then the screen closes once`() = runTest {
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.closeEvents.test {
            runCurrent()
            expectNoEvents()

            state.value = LiveCallState.Ended(LiveCallEndReason.Declined)
            runCurrent()
            expectNoEvents()

            advanceTimeBy(2_001)
            awaitItem()
            expectNoEvents()
        }
    }

    @Test
    fun `Given no call When the screen opens Then it closes`() = runTest {
        state.value = LiveCallState.Idle
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.closeEvents.test { awaitItem() }
    }

    @Test
    fun `Given a ringing call When the user answers or hangs up Then the manager gets the action`() = runTest {
        val viewModel = LiveCallViewModel(manager, clock)

        viewModel.answer()
        viewModel.hangUp()

        verify(exactly = 1) { manager.answer() }
        verify(exactly = 1) { manager.hangUp() }
    }
}
