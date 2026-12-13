package io.homeassistant.companion.android.livecall

import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * A call that Home Assistant asks the app to ring for.
 *
 * @property serverId the server that holds the live pipeline
 * @property pipelineId a pipeline that supports live runs
 * @property startMessage what Home Assistant says first when the user answers
 */
@Parcelize
data class LiveCallRequest(val serverId: Int, val pipelineId: String, val startMessage: String?) : Parcelable

/** State of the live call of the app. The app has at most one call. */
sealed interface LiveCallState {
    data object Idle : LiveCallState

    /** The call rings and waits for the user. */
    data object Ringing : LiveCallState

    /** The user answered, the live run is not started yet. */
    data object Connecting : LiveCallState

    data class InCall(val transcript: LiveCallTranscript = LiveCallTranscript()) : LiveCallState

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
