package io.homeassistant.companion.android.livecall

import android.content.Context
import android.os.Build
import androidx.core.telecom.CallException
import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.util.SdkVersion
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCallManagerTest {

    private val request = LiveCallRequest(serverId = 1, pipelineId = "conversation.live", startMessage = "Hi")
    private val context: Context = mockk { every { getString(any()) } returns "Home Assistant" }
    private val session: LiveCallSession = mockk()
    private val telecom: LiveCallTelecom = mockk()
    private val control: LiveCallControl = mockk(relaxed = true)

    /** The callbacks that the system uses, set when the call is added. */
    private val systemAnswers = slot<() -> Unit>()
    private val systemHangsUp = slot<() -> Unit>()

    private val manager = LiveCallManager(context, session, { telecom }, EmptyCoroutineContext)

    @BeforeEach
    fun setUp() {
        SdkVersion.sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM
        coEvery {
            telecom.holdIncomingCall("Home Assistant", capture(systemAnswers), capture(systemHangsUp), any())
        } coAnswers {
            arg<suspend LiveCallControl.() -> Unit>(3).invoke(control)
        }
    }

    /** A session that starts, reports [delta] and then lasts until the user hangs up. */
    private fun mockSessionUntilHangUp(delta: AssistChatLogDelta? = null) {
        coEvery { session.run(request, any(), any(), any()) } coAnswers {
            arg<() -> Unit>(2).invoke()
            delta?.let { arg<(AssistChatLogDelta) -> Unit>(3).invoke(it) }
            arg<Job>(1).join()
            LiveCallEndReason.HungUpByUser
        }
    }

    @Test
    fun `Given a ringing call When the user answers and later hangs up Then the states follow the call`() = runTest {
        val delta = AssistChatLogDelta(role = "assistant", content = "Hello")
        mockSessionUntilHangUp(delta)

        manager.state.test {
            assertEquals(LiveCallState.Idle, awaitItem())
            launch { manager.runCall(request) }
            assertEquals(LiveCallState.Ringing, awaitItem())

            manager.answer()
            assertEquals(LiveCallState.Connecting, awaitItem())
            assertEquals(LiveCallState.InCall(), awaitItem())
            val transcript = LiveCallTranscript() + delta
            assertEquals(LiveCallState.InCall(transcript), awaitItem())

            manager.hangUp()
            assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByUser, transcript), awaitItem())
        }
        coVerify(exactly = 1) { control.answer() }
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.HungUpByUser) }
    }

    @Test
    fun `Given a ringing call When the user declines Then no session starts and the system gets the reason`() = runTest {
        launch { manager.runCall(request) }
        runCurrent()

        manager.hangUp()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.Declined), manager.state.value)
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.Declined) }
        coVerify(exactly = 0) { session.run(any(), any(), any(), any()) }
        coVerify(exactly = 0) { control.answer() }
    }

    @Test
    fun `Given a ringing call When nobody answers in time Then the call is missed`() = runTest {
        launch { manager.runCall(request) }

        advanceUntilIdle()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.Missed), manager.state.value)
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.Missed) }
    }

    @Test
    fun `Given a ringing call When the system answers and hangs up Then the app does not answer again`() = runTest {
        mockSessionUntilHangUp()
        launch { manager.runCall(request) }
        runCurrent()

        systemAnswers.captured()
        runCurrent()
        assertEquals(LiveCallState.InCall(), manager.state.value)

        systemHangsUp.captured()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByUser), manager.state.value)
        coVerify(exactly = 0) { control.answer() }
    }

    @Test
    fun `Given an answered call When Home Assistant hangs up Then the system gets the reason`() = runTest {
        coEvery { session.run(request, any(), any(), any()) } returns LiveCallEndReason.HungUpByHomeAssistant
        launch { manager.runCall(request) }
        runCurrent()

        manager.answer()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByHomeAssistant), manager.state.value)
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.HungUpByHomeAssistant) }
    }

    @Test
    fun `Given a system that refuses the call When the call is reported Then it ends with an error`() = runTest {
        coEvery { telecom.holdIncomingCall(any(), any(), any(), any()) } throws
            CallException(CallException.ERROR_CANNOT_HOLD_CURRENT_ACTIVE_CALL)

        manager.runCall(request)

        val state = manager.state.value as LiveCallState.Ended
        assertEquals(LiveCallEndReason.Error::class, state.reason::class)
    }

    @Test
    fun `Given a call in progress When another call is run Then it is ignored`() = runTest {
        launch { manager.runCall(request) }
        runCurrent()

        manager.runCall(request)

        assertEquals(LiveCallState.Ringing, manager.state.value)
        assertFalse(manager.reportIncomingCall(request))
        manager.hangUp()
    }

    @Test
    fun `Given Android 7 When a call is reported Then it is refused`() {
        SdkVersion.sdkInt = Build.VERSION_CODES.N

        assertFalse(manager.isSupported)
        assertFalse(manager.reportIncomingCall(request))
    }
}
