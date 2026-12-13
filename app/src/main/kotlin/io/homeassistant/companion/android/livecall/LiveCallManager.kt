package io.homeassistant.companion.android.livecall

import android.content.Context
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallException
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.util.SdkVersion
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** How long a call rings before it counts as missed. */
private val RING_TIMEOUT = 45.seconds

/**
 * Owns the live call of the app: a call from Home Assistant that rings on the device and, when
 * the user answers, becomes a live voice session with an Assist pipeline.
 *
 * [reportIncomingCall] is the entry point for every source of a call, like a button or a push
 * notification.
 */
@Singleton
class LiveCallManager(
    private val context: Context,
    private val session: LiveCallSession,
    // A provider, because the Telecom API of the app needs Android 8
    private val telecom: Provider<LiveCallTelecom>,
    // The audio of the call goes through this context, so it stays off the main thread
    private val callContext: CoroutineContext,
) {
    @Inject
    internal constructor(
        @ApplicationContext context: Context,
        session: LiveCallSession,
        telecom: Provider<LiveCallTelecom>,
    ) : this(context, session, telecom, Dispatchers.Default)

    private val _state = MutableStateFlow<LiveCallState>(LiveCallState.Idle)

    /** State of the current call, or of the last one when it ended. */
    val state: StateFlow<LiveCallState> = _state.asStateFlow()

    private val activeCall = AtomicReference<ActiveCall?>()

    /** Whether the device can show a live call. */
    val isSupported: Boolean
        @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.O)
        get() = SdkVersion.isAtLeast(Build.VERSION_CODES.O)

    /**
     * Makes the device ring for a call from Home Assistant. The call shows as an incoming call
     * of the system, and the live session of [request] starts when the user answers.
     *
     * Can be called from the background, for example for a push notification with high priority.
     *
     * @return `false` when the device cannot show a live call, or already has one
     */
    fun reportIncomingCall(request: LiveCallRequest): Boolean {
        if (!isSupported || activeCall.get() != null) {
            Timber.w("Cannot report a live call: supported=$isSupported")
            return false
        }
        ContextCompat.startForegroundService(context, LiveCallService.newIncomingCallIntent(context, request))
        return true
    }

    /** The user answers the ringing call. */
    fun answer() {
        activeCall.get()?.answer?.complete(Answer.ByUser)
    }

    /** The user declines the ringing call, or ends the call in progress. */
    fun hangUp() {
        activeCall.get()?.run {
            answer.complete(Answer.Declined)
            hangUp.complete(Unit)
        }
    }

    /**
     * Holds the call for [request] from the first ring until it ended, and releases everything
     * that it used. Does nothing when there is a call already.
     *
     * The caller keeps the process alive and shows the notification of the call, see
     * [LiveCallService].
     */
    @RequiresApi(Build.VERSION_CODES.O)
    internal suspend fun runCall(request: LiveCallRequest) = withContext(callContext) {
        val call = ActiveCall()
        if (!activeCall.compareAndSet(null, call)) {
            Timber.w("Ignoring a live call, there is one already")
            return@withContext
        }
        _state.value = LiveCallState.Ringing
        var reason: LiveCallEndReason = LiveCallEndReason.Error(message = null)
        try {
            reason = holdCall(request, call)
        } catch (e: CallException) {
            Timber.e(e, "The system refused the live call")
            reason = LiveCallEndReason.Error(e.message)
        } catch (e: UnsupportedOperationException) {
            Timber.e(e, "The device does not support calls of apps")
            reason = LiveCallEndReason.Error(e.message)
        } finally {
            activeCall.set(null)
            _state.update { state ->
                LiveCallState.Ended(reason, (state as? LiveCallState.InCall)?.transcript ?: LiveCallTranscript())
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun holdCall(request: LiveCallRequest, call: ActiveCall): LiveCallEndReason {
        var reason: LiveCallEndReason = LiveCallEndReason.Error(message = null)
        telecom.get().holdIncomingCall(
            callerName = context.getString(commonR.string.app_name),
            onAnswered = { call.answer.complete(Answer.BySystem) },
            onHangUp = { hangUp() },
        ) {
            reason = when (withTimeoutOrNull(RING_TIMEOUT) { call.answer.await() }) {
                null -> LiveCallEndReason.Missed

                Answer.Declined -> LiveCallEndReason.Declined

                Answer.ByUser -> {
                    answer()
                    runSession(request, call)
                }

                Answer.BySystem -> runSession(request, call)
            }
            disconnect(reason)
        }
        return reason
    }

    private suspend fun runSession(request: LiveCallRequest, call: ActiveCall): LiveCallEndReason {
        _state.value = LiveCallState.Connecting
        return session.run(
            request = request,
            hangUp = call.hangUp,
            onStarted = { _state.value = LiveCallState.InCall() },
            onChatLogDelta = { delta ->
                _state.update { state ->
                    if (state is LiveCallState.InCall) state.copy(transcript = state.transcript + delta) else state
                }
            },
        )
    }
}

private sealed interface Answer {
    data object ByUser : Answer

    /** The system answered for the user, and knows that the call is answered. */
    data object BySystem : Answer
    data object Declined : Answer
}

private class ActiveCall {
    val answer = CompletableDeferred<Answer>()
    val hangUp = CompletableDeferred<Unit>()
}
