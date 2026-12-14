package io.homeassistant.companion.android.livecall

import android.os.PowerManager
import io.homeassistant.companion.android.testing.unit.FakeClock
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val earpiece = LiveCallAudioOutput("1", LiveCallAudioOutputType.Earpiece, "Earpiece")
private val speaker = LiveCallAudioOutput("2", LiveCallAudioOutputType.Speaker, "Speaker")
private val headset = LiveCallAudioOutput("3", LiveCallAudioOutputType.Bluetooth, "Pixel Buds")
private val wired = LiveCallAudioOutput("4", LiveCallAudioOutputType.WiredHeadset, "Headset")

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCallProximityTest {

    private var held = false
    private val lock: PowerManager.WakeLock = mockk {
        every { acquire() } answers { held = true }
        every { release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) } answers { held = false }
        every { isHeld } answers { held }
    }
    private val powerManager: PowerManager = mockk {
        every { isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) } returns true
        every { newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, any()) } returns lock
    }
    private val state = MutableStateFlow<LiveCallState>(LiveCallState.Ringing)
    private val audioState = MutableStateFlow(LiveCallAudioState(output = earpiece))
    private val inCall = LiveCallState.InCall(startedAt = FakeClock().currentInstant)

    @Test
    fun `Given the earpiece When the call rings, is answered and ends Then the lock is held only while answered`() = runTest {
        val job = launch { LiveCallProximity(powerManager).holdDuringCall(state, audioState) }
        runCurrent()
        assertFalse(held)

        state.value = LiveCallState.Connecting
        runCurrent()
        assertTrue(held)

        state.value = inCall
        runCurrent()
        assertTrue(held)
        verify(exactly = 1) { lock.acquire() }

        state.value = LiveCallState.Ended(LiveCallEndReason.HungUpByHomeAssistant)
        runCurrent()
        assertFalse(held)
        job.cancel()
    }

    @Test
    fun `Given an answered call When the output changes Then the lock is held only on the earpiece`() = runTest {
        state.value = inCall
        val job = launch { LiveCallProximity(powerManager).holdDuringCall(state, audioState) }
        runCurrent()
        assertTrue(held)

        listOf(speaker, headset, wired).forEach { output ->
            audioState.value = LiveCallAudioState(output = output)
            runCurrent()
            assertFalse(held)

            audioState.value = LiveCallAudioState(output = earpiece)
            runCurrent()
            assertTrue(held)
        }
        job.cancel()
    }

    @Test
    fun `Given a held lock When the call is cancelled Then the lock is released`() = runTest {
        state.value = inCall
        val job = launch { LiveCallProximity(powerManager).holdDuringCall(state, audioState) }
        runCurrent()
        assertTrue(held)

        job.cancel()
        runCurrent()

        assertFalse(held)
    }

    @Test
    fun `Given a device without a proximity lock When a call is answered Then nothing is held`() = runTest {
        every { powerManager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) } returns false
        state.value = inCall

        LiveCallProximity(powerManager).holdDuringCall(state, audioState)
        LiveCallProximity(powerManager = null).holdDuringCall(state, audioState)

        verify(exactly = 0) { powerManager.newWakeLock(any(), any()) }
    }
}
