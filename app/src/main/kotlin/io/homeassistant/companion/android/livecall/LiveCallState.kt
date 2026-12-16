package io.homeassistant.companion.android.livecall

import android.content.Context
import io.homeassistant.companion.android.common.R as commonR
import kotlin.time.Instant

/**
 * A call that Home Assistant asks the app to ring for.
 *
 * @property serverId the server that holds the live conversation entity
 * @property entityId the live conversation entity that the user talks with
 * @property startMessage what Home Assistant says first when the user answers
 * @property callerName the name of the assistant that calls, `null` to show the name of the app
 */
data class LiveCallRequest(
    val serverId: Int,
    val entityId: String,
    val startMessage: String?,
    val callerName: String? = null,
)

/**
 * Who calls, as the call screen, the notification and the system show it.
 *
 * @property location the name of the server of the call, `null` when it is not known
 */
data class LiveCallCaller(val name: String, val location: String?)

/** @return the caller of [request]. A request without a caller name shows the name of the app. */
internal fun Context.liveCallCaller(request: LiveCallRequest?, location: String? = null): LiveCallCaller =
    LiveCallCaller(
        name = request?.callerName?.takeIf { it.isNotBlank() } ?: getString(commonR.string.app_name),
        location = location,
    )

/** State of the live call of the app. The app has at most one call. */
sealed interface LiveCallState {
    data object Idle : LiveCallState

    /** The call rings and waits for the user. */
    data object Ringing : LiveCallState

    /** The user answered, the live run is not started yet. */
    data object Connecting : LiveCallState

    /** @property startedAt when the live run started, the call duration counts from here */
    data class InCall(val startedAt: Instant, val transcript: LiveCallTranscript = LiveCallTranscript()) :
        LiveCallState

    data class Ended(val reason: LiveCallEndReason, val transcript: LiveCallTranscript = LiveCallTranscript()) :
        LiveCallState
}

sealed interface LiveCallEndReason {
    /** The user declined the ringing call. */
    data object Declined : LiveCallEndReason

    /** The user did not answer in time. */
    data object Missed : LiveCallEndReason

    data object HungUpByUser : LiveCallEndReason

    data object HungUpByHomeAssistant : LiveCallEndReason

    /** The connection to the server was lost, or the live run did not start. */
    data object ConnectionLost : LiveCallEndReason

    /** @property message the error of the server or of the audio of the phone, when there is one */
    data class Error(val message: String?) : LiveCallEndReason
}

/**
 * A device that can play and record the audio of the call.
 *
 * @property id identifies the output for the system during one call
 * @property name the name that the system gives, for Bluetooth the name of the device
 */
data class LiveCallAudioOutput(val id: String, val type: LiveCallAudioOutputType, val name: String)

sealed interface LiveCallAudioOutputType {
    data object Earpiece : LiveCallAudioOutputType
    data object Speaker : LiveCallAudioOutputType
    data object Bluetooth : LiveCallAudioOutputType
    data object WiredHeadset : LiveCallAudioOutputType
    data object Other : LiveCallAudioOutputType
}

/**
 * Audio controls of the call, as the system reports them.
 *
 * @property muted Home Assistant gets silence instead of the microphone
 * @property outputs the outputs that the user can select now
 * @property output the output in use, `null` until the system reported one
 */
data class LiveCallAudioState(
    val muted: Boolean = false,
    val outputs: List<LiveCallAudioOutput> = emptyList(),
    val output: LiveCallAudioOutput? = null,
)
