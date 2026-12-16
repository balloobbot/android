package io.homeassistant.companion.android.livecall

import android.content.Context
import android.os.Build
import androidx.core.telecom.CallException
import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.util.SdkVersion
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private val earpiece = LiveCallAudioOutput("1", LiveCallAudioOutputType.Earpiece, "Earpiece")
private val speaker = LiveCallAudioOutput("2", LiveCallAudioOutputType.Speaker, "Speaker")
private val headset = LiveCallAudioOutput("3", LiveCallAudioOutputType.Bluetooth, "Pixel Buds")

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCallManagerTest {

    private val request = LiveCallRequest(serverId = 1, entityId = "live_conversation.live", startMessage = "Hi")
    private val context: Context = mockk { every { getString(any()) } returns "Home Assistant" }
    private val session: LiveCallSession = mockk()
    private val telecom: LiveCallTelecom = mockk()
    private val systemMuted = MutableStateFlow(false)
    private val systemOutputs = MutableStateFlow(listOf(earpiece, speaker))
    private val systemOutput = MutableStateFlow(earpiece)
    private val control: LiveCallControl = mockk(relaxed = true) {
        every { muted } returns systemMuted
        every { audioOutputs } returns systemOutputs
        every { audioOutput } returns systemOutput
    }
    private val clock = FakeClock()

    /** The callbacks that the system uses, set when the call is added. */
    private val systemAnswers = slot<() -> Unit>()
    private val systemHangsUp = slot<() -> Unit>()

    private val serverManager: ServerManager = mockk {
        coEvery { getServer(1) } returns mockk { every { friendlyName } returns "Home" }
    }

    private val manager = LiveCallManager(context, session, { telecom }, serverManager, clock, EmptyCoroutineContext)

    @BeforeEach
    fun setUp() {
        SdkVersion.sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM
        coEvery {
            telecom.holdIncomingCall(any(), capture(systemAnswers), capture(systemHangsUp), any())
        } coAnswers {
            arg<suspend LiveCallControl.() -> Unit>(3).invoke(control)
        }
    }

    /** A session that starts, reports [delta] and then lasts until the user hangs up. */
    private fun mockSessionUntilHangUp(delta: AssistChatLogDelta? = null) {
        coEvery { session.run(request, any(), any(), any(), any()) } coAnswers {
            arg<() -> Unit>(3).invoke()
            delta?.let { arg<(AssistChatLogDelta) -> Unit>(4).invoke(it) }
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
            assertEquals(LiveCallState.InCall(clock.currentInstant), awaitItem())
            val transcript = LiveCallTranscript() + delta
            assertEquals(LiveCallState.InCall(clock.currentInstant, transcript), awaitItem())

            manager.hangUp()
            assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByUser, transcript), awaitItem())
        }
        coVerify(exactly = 1) { control.answer() }
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.HungUpByUser) }
    }

    @Test
    fun `Given a request with a caller name When the call rings Then the caller has the name and the server name`() = runTest {
        launch { manager.runCall(request.copy(callerName = "Agent Smith")) }
        runCurrent()

        assertEquals(LiveCallCaller(name = "Agent Smith", location = "Home"), manager.caller.value)
        coVerify(exactly = 1) { telecom.holdIncomingCall("Agent Smith", any(), any(), any()) }
        manager.hangUp()
    }

    @Test
    fun `Given a request without a caller name When the call rings Then the caller has the name of the app`() = runTest {
        coEvery { serverManager.getServer(1) } returns null

        launch { manager.runCall(request.copy(callerName = " ")) }
        runCurrent()

        assertEquals(LiveCallCaller(name = "Home Assistant", location = null), manager.caller.value)
        coVerify(exactly = 1) { telecom.holdIncomingCall("Home Assistant", any(), any(), any()) }
        manager.hangUp()
    }

    @Test
    fun `Given a ringing call When the user declines Then no session starts and the system gets the reason`() = runTest {
        launch { manager.runCall(request) }
        runCurrent()

        manager.hangUp()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.Declined), manager.state.value)
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.Declined) }
        coVerify(exactly = 0) { session.run(any(), any(), any(), any(), any()) }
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
        assertEquals(LiveCallState.InCall(clock.currentInstant), manager.state.value)

        systemHangsUp.captured()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByUser), manager.state.value)
        coVerify(exactly = 0) { control.answer() }
    }

    @Test
    fun `Given an answered call When Home Assistant hangs up Then the system gets the reason`() = runTest {
        coEvery { session.run(request, any(), any(), any(), any()) } returns LiveCallEndReason.HungUpByHomeAssistant
        launch { manager.runCall(request) }
        runCurrent()

        manager.answer()
        runCurrent()

        assertEquals(LiveCallState.Ended(LiveCallEndReason.HungUpByHomeAssistant), manager.state.value)
        coVerify(exactly = 1) { control.disconnect(LiveCallEndReason.HungUpByHomeAssistant) }
    }

    @Test
    fun `Given an answered call When the user mutes Then the session gets silence and the system is muted`() = runTest {
        val sessionMuted = slot<() -> Boolean>()
        coEvery { session.run(request, any(), capture(sessionMuted), any(), any()) } coAnswers {
            arg<Job>(1).join()
            LiveCallEndReason.HungUpByUser
        }
        launch { manager.runCall(request) }
        runCurrent()
        manager.answer()
        runCurrent()
        assertFalse(sessionMuted.captured())

        manager.setMuted(true)
        runCurrent()

        assertTrue(sessionMuted.captured())
        assertTrue(manager.audioState.value.muted)
        verify(exactly = 1) { control.setMuted(true) }

        manager.hangUp()
        runCurrent()

        // The microphone of the device does not stay muted after the call
        verify(exactly = 1) { control.setMuted(false) }
        assertEquals(LiveCallAudioState(), manager.audioState.value)
    }

    @Test
    fun `Given an answered call When the system mutes it Then the session gets silence`() = runTest {
        val sessionMuted = slot<() -> Boolean>()
        coEvery { session.run(request, any(), capture(sessionMuted), any(), any()) } coAnswers {
            arg<Job>(1).join()
            LiveCallEndReason.HungUpByUser
        }
        launch { manager.runCall(request) }
        runCurrent()
        manager.answer()
        runCurrent()

        // For example the mute button of a headset
        systemMuted.value = true
        runCurrent()

        assertTrue(sessionMuted.captured())
        assertTrue(manager.audioState.value.muted)

        systemMuted.value = false
        runCurrent()

        assertFalse(sessionMuted.captured())
        manager.hangUp()
    }

    @Test
    fun `Given a call When the system reports its audio outputs Then the state has them and the user can select one`() = runTest {
        launch { manager.runCall(request) }
        runCurrent()

        assertEquals(LiveCallAudioState(outputs = listOf(earpiece, speaker), output = earpiece), manager.audioState.value)

        manager.selectAudioOutput(speaker)
        runCurrent()
        coVerify(exactly = 1) { control.selectAudioOutput(speaker) }

        systemOutput.value = speaker
        systemOutputs.value = listOf(earpiece, speaker, headset)
        runCurrent()

        assertEquals(
            LiveCallAudioState(outputs = listOf(earpiece, speaker, headset), output = speaker),
            manager.audioState.value,
        )
        manager.hangUp()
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
    fun `Given a ringing call When the caller of the call is cancelled Then the call ends and a new call can ring`() = runTest {
        val caller = launch { manager.runCall(request) }
        runCurrent()
        assertEquals(LiveCallState.Ringing, manager.state.value)

        caller.cancelAndJoin()

        assertTrue(manager.state.value is LiveCallState.Ended)
        launch { manager.runCall(request) }
        runCurrent()
        assertEquals(LiveCallState.Ringing, manager.state.value)
        manager.hangUp()
    }

    @Test
    fun `Given Android 7 When a call is reported Then it is refused`() {
        SdkVersion.sdkInt = Build.VERSION_CODES.N

        assertFalse(manager.isSupported)
        assertFalse(manager.reportIncomingCall(request))
    }
}
