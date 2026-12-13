package io.homeassistant.companion.android.livecall

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class LiveCallViewModelTest {

    private val state = MutableStateFlow<LiveCallState>(LiveCallState.Ringing)
    private val manager: LiveCallManager = mockk(relaxed = true) { every { state } returns this@LiveCallViewModelTest.state }

    @Test
    fun `Given a call When its state changes Then the screen shows the status and the messages with text`() = runTest {
        val viewModel = LiveCallViewModel(manager)

        viewModel.uiState.test {
            assertEquals(LiveCallUiState(LiveCallStatus.Ringing), awaitItem())

            state.value = LiveCallState.Connecting
            assertEquals(LiveCallUiState(LiveCallStatus.Connecting), awaitItem())

            val transcript = LiveCallTranscript() +
                AssistChatLogDelta(role = "assistant", content = "Hello") +
                AssistChatLogDelta(role = "user")
            state.value = LiveCallState.InCall(transcript)
            val messages = listOf(LiveCallTranscriptMessage(LiveCallSpeaker.HomeAssistant, "Hello"))
            assertEquals(LiveCallUiState(LiveCallStatus.InCall, messages), awaitItem())

            state.value = LiveCallState.Ended(LiveCallEndReason.HungUpByHomeAssistant, transcript)
            assertEquals(
                LiveCallUiState(LiveCallStatus.Ended(LiveCallEndReason.HungUpByHomeAssistant), messages),
                awaitItem(),
            )
        }
    }

    @Test
    fun `Given a call that ended When the end was shown Then the screen closes once`() = runTest {
        val viewModel = LiveCallViewModel(manager)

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
        val viewModel = LiveCallViewModel(manager)

        viewModel.closeEvents.test { awaitItem() }
    }

    @Test
    fun `Given a ringing call When the user answers or hangs up Then the manager gets the action`() = runTest {
        val viewModel = LiveCallViewModel(manager)

        viewModel.answer()
        viewModel.hangUp()

        verify(exactly = 1) { manager.answer() }
        verify(exactly = 1) { manager.hangUp() }
    }
}
