package io.homeassistant.companion.android.livecall

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.telecom.DisconnectCause
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallException
import androidx.core.telecom.CallsManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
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

    /**
     * Whether the microphone is muted for the system. It also changes without the app, for example
     * from a button of a headset or a car.
     */
    val muted: Flow<Boolean>

    /** Mutes the microphone for the system, so that [muted] and every other mute control agree. */
    fun setMuted(muted: Boolean)

    /** The audio outputs that the system offers for the call. */
    val audioOutputs: Flow<List<LiveCallAudioOutput>>

    /** The audio output that the call uses. */
    val audioOutput: Flow<LiveCallAudioOutput>

    /** Asks the system to move the call to [output], one of [audioOutputs]. */
    suspend fun selectAudioOutput(output: LiveCallAudioOutput)
}

/**
 * Reports the call to the system as a self-managed call with the Telecom API. The system then
 * knows about the call: it handles audio focus and audio routing, other calls, and lets a watch,
 * a car or a headset answer and end the call.
 */
@RequiresApi(Build.VERSION_CODES.O)
class LiveCallTelecom @Inject constructor(@ApplicationContext private val context: Context) {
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
            launch { CallControl(this@addCall, context.getSystemService<AudioManager>()).block() }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private class CallControl(private val scope: CallControlScope, private val audioManager: AudioManager?) :
    LiveCallControl {

    /** The outputs that the system offered last, by [LiveCallAudioOutput.id]. */
    private val endpoints = AtomicReference<Map<String, CallEndpointCompat>>(emptyMap())

    override val muted: Flow<Boolean> = scope.isMuted

    override val audioOutputs: Flow<List<LiveCallAudioOutput>> = scope.availableEndpoints.map { available ->
        endpoints.set(available.associateBy { it.identifier.toString() })
        available.map { it.toAudioOutput() }
    }

    override val audioOutput: Flow<LiveCallAudioOutput> = scope.currentCallEndpoint.map { it.toAudioOutput() }

    override fun setMuted(muted: Boolean) {
        // Telecom has no mute request for a call of an app: it follows the mute of the microphone
        audioManager?.isMicrophoneMute = muted
    }

    override suspend fun selectAudioOutput(output: LiveCallAudioOutput) {
        val endpoint = endpoints.get()[output.id] ?: return
        val result = scope.requestEndpointChange(endpoint)
        Timber.d("Telecom audio output ${output.type}: $result")
    }

    override suspend fun answer() {
        val result = scope.answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL)
        Timber.d("Telecom answer: $result")
    }

    override suspend fun disconnect(reason: LiveCallEndReason) {
        val result = scope.disconnect(reason.toDisconnectCause())
        Timber.d("Telecom disconnect: $result")
    }
}

@RequiresApi(Build.VERSION_CODES.O)
private fun CallEndpointCompat.toAudioOutput(): LiveCallAudioOutput = LiveCallAudioOutput(
    id = identifier.toString(),
    type = when (type) {
        CallEndpointCompat.TYPE_EARPIECE -> LiveCallAudioOutputType.Earpiece
        CallEndpointCompat.TYPE_SPEAKER -> LiveCallAudioOutputType.Speaker
        CallEndpointCompat.TYPE_BLUETOOTH -> LiveCallAudioOutputType.Bluetooth
        CallEndpointCompat.TYPE_WIRED_HEADSET -> LiveCallAudioOutputType.WiredHeadset
        else -> LiveCallAudioOutputType.Other
    },
    name = name.toString(),
)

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
