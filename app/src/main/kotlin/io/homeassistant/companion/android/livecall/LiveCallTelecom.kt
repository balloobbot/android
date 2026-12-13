package io.homeassistant.companion.android.livecall

import android.content.Context
import android.net.Uri
import android.os.Build
import android.telecom.DisconnectCause
import androidx.annotation.RequiresApi
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallException
import androidx.core.telecom.CallsManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Address of the caller for the system. The system needs one, but a call from Home Assistant has
 * no number to call back.
 */
private val CALLER_ADDRESS = Uri.fromParts("sip", "home-assistant", null)

/** What the app tells the system about the call that [LiveCallTelecom.holdIncomingCall] holds. */
interface LiveCallControl {
    /** Tells the system that the user answered in the app. */
    suspend fun answer()

    /** Tells the system that the call ended, and why. */
    suspend fun disconnect(reason: LiveCallEndReason)
}

/**
 * Reports the call to the system as a self-managed call with the Telecom API. The system then
 * knows about the call: it handles audio focus and audio routing, other calls, and lets a watch,
 * a car or a headset answer and end the call.
 */
@RequiresApi(Build.VERSION_CODES.O)
class LiveCallTelecom @Inject constructor(@ApplicationContext context: Context) {
    private val callsManager = CallsManager(context)

    /**
     * Adds an incoming call from [callerName] to the system and holds it while [block] runs.
     * [block] must end the call with [LiveCallControl.disconnect], also when the system ended it.
     *
     * @param onAnswered the system answered the call for the user, for example from a headset
     * @param onHangUp the system ended the call, or asks to end it
     * @throws CallException when the system refuses the call
     * @throws UnsupportedOperationException when the device has no Telecom service
     */
    suspend fun holdIncomingCall(
        callerName: String,
        onAnswered: () -> Unit,
        onHangUp: () -> Unit,
        block: suspend LiveCallControl.() -> Unit,
    ) {
        callsManager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
        callsManager.addCall(
            callAttributes = CallAttributesCompat(
                displayName = callerName,
                address = CALLER_ADDRESS,
                direction = CallAttributesCompat.DIRECTION_INCOMING,
                callType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
                // The call cannot be put on hold
                callCapabilities = 0,
            ),
            onAnswer = { onAnswered() },
            onDisconnect = { onHangUp() },
            onSetActive = {},
            // Asked when the user takes another call: without hold, the live call ends
            onSetInactive = { onHangUp() },
        ) {
            launch { CallControl(this@addCall).block() }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private class CallControl(private val scope: CallControlScope) : LiveCallControl {
    override suspend fun answer() {
        val result = scope.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        Timber.d("Telecom answer: $result")
    }

    override suspend fun disconnect(reason: LiveCallEndReason) {
        val result = scope.disconnect(reason.toDisconnectCause())
        Timber.d("Telecom disconnect: $result")
    }
}

/** The causes that the system accepts from an app. */
private fun LiveCallEndReason.toDisconnectCause(): DisconnectCause = DisconnectCause(
    when (this) {
        LiveCallEndReason.Declined -> DisconnectCause.REJECTED

        LiveCallEndReason.Missed -> DisconnectCause.MISSED

        LiveCallEndReason.HungUpByUser -> DisconnectCause.LOCAL

        LiveCallEndReason.HungUpByHomeAssistant -> DisconnectCause.REMOTE

        LiveCallEndReason.ConnectionLost,
        is LiveCallEndReason.Error,
        -> DisconnectCause.ERROR
    },
)
