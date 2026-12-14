package io.homeassistant.companion.android.livecall

import android.annotation.SuppressLint
import android.content.Context
import android.os.PowerManager
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import timber.log.Timber

private const val WAKE_LOCK_TAG = "HomeAssistant::LiveCallProximity"

/**
 * Turns the screen off while the phone is at the ear in a call, as the phone app does. Without
 * it, the cheek of the user presses the buttons of the call screen.
 */
class LiveCallProximity(private val powerManager: PowerManager?) {

    @Inject
    internal constructor(@ApplicationContext context: Context) : this(context.getSystemService<PowerManager>())

    /**
     * Lets the proximity sensor turn the screen off while the call of [state] is answered and
     * its audio plays on the earpiece, until this is cancelled. Does nothing on a device that
     * cannot do this, for example one without a proximity sensor.
     */
    // The lock is released when the call ends or the collection is cancelled
    @SuppressLint("WakelockTimeout")
    suspend fun holdDuringCall(state: Flow<LiveCallState>, audioState: Flow<LiveCallAudioState>) {
        val lock = powerManager
            ?.takeIf { it.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) }
            ?.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, WAKE_LOCK_TAG)
            ?: return
        try {
            combine(state, audioState) { call, audio ->
                call.isAnswered() && audio.output?.type == LiveCallAudioOutputType.Earpiece
            }.distinctUntilChanged().collect { atEar ->
                Timber.d("Screen off at the ear: $atEar")
                if (atEar) lock.acquire() else lock.releaseAwayFromEar()
            }
        } finally {
            lock.releaseAwayFromEar()
        }
    }
}

private fun LiveCallState.isAnswered(): Boolean = this is LiveCallState.Connecting || this is LiveCallState.InCall

/** Releases the lock. A screen that is off at the ear stays off until the phone leaves the ear. */
private fun PowerManager.WakeLock.releaseAwayFromEar() {
    if (isHeld) release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY)
}
