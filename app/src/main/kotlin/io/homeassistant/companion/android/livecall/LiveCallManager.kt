package io.homeassistant.companion.android.livecall

import android.content.Context
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.telecom.CallException
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.SdkVersion
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** How long a call rings before it counts as missed. */
private val RING_TIMEOUT = 45.seconds

/**
 * Owns the live call of the app: a call from Home Assistant that rings on the device and, when
 * the user answers, becomes a live voice session with a live conversation entity.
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
    private val serverManager: ServerManager,
    private val clock: Clock,
    // The audio of the call goes through this context, so it stays off the main thread
    private val callContext: CoroutineContext,
) {
    @Inject
    internal constructor(
        @ApplicationContext context: Context,
        session: LiveCallSession,
        telecom: Provider<LiveCallTelecom>,
        serverManager: ServerManager,
        clock: Clock,
    ) : this(context, session, telecom, serverManager, clock, Dispatchers.Default)

    private val _state = MutableStateFlow<LiveCallState>(LiveCallState.Idle)

    /** State of the current call, or of the last one when it ended. */
    val state: StateFlow<LiveCallState> = _state.asStateFlow()

    private val _caller = MutableStateFlow<LiveCallCaller?>(null)

    /** Who calls in the current call, or called in the last one. `null` before the first call. */
    val caller: StateFlow<LiveCallCaller?> = _caller.asStateFlow()

    private val _audioState = MutableStateFlow(LiveCallAudioState())

    /** Audio controls of the current call. */
    val audioState: StateFlow<LiveCallAudioState> = _audioState.asStateFlow()

    private val activeCall = AtomicReference<ActiveCall?>()

    /** Lives as long as the app, like this manager. [runCall] waits for its call and cancels it. */
    private val callScope = CoroutineScope(SupervisorJob())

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

    /** Mutes or unmutes the microphone of the call. */
    fun setMuted(muted: Boolean) {
        val call = activeCall.get() ?: return
        _audioState.update { it.copy(muted = muted) }
        call.muteRequests.trySend(muted)
    }

    /** Moves the audio of the call to [output], one of the outputs in [audioState]. */
    fun selectAudioOutput(output: LiveCallAudioOutput) {
        activeCall.get()?.outputRequests?.trySend(output)
    }

    /**
     * Holds the call for [request] from the first ring until it ended, and releases everything
     * that it used. Does nothing when there is a call already.
     *
     * The caller keeps the process alive and shows the notification of the call, see
     * [LiveCallService].
     */
    @RequiresApi(Build.VERSION_CODES.O)
    internal suspend fun runCall(request: LiveCallRequest) {
        // The Telecom library and the system keep the context of the call for a time after the call
        // ended. In a scope of its own, that context does not hold the caller, which is a service
        // that is destroyed by then.
        val call = callScope.async(currentCoroutineContext().minusKey(Job) + callContext) { runCallToEnd(request) }
        try {
            call.await()
        } finally {
            withContext(NonCancellable) { call.cancelAndJoin() }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun runCallToEnd(request: LiveCallRequest) {
        val call = ActiveCall()
        if (!activeCall.compareAndSet(null, call)) {
            Timber.w("Ignoring a live call, there is one already")
            return
        }
        var reason: LiveCallEndReason = LiveCallEndReason.Error(message = null)
        try {
            val caller = context.liveCallCaller(
                request = request,
                location = serverManager.getServer(request.serverId)?.friendlyName,
            )
            _caller.value = caller
            _state.value = LiveCallState.Ringing
            reason = holdCall(request, caller, call)
        } catch (e: CallException) {
            Timber.e(e, "The system refused the live call")
            reason = LiveCallEndReason.Error(e.message)
        } catch (e: UnsupportedOperationException) {
            Timber.e(e, "The device does not support calls of apps")
            reason = LiveCallEndReason.Error(e.message)
        } finally {
            activeCall.set(null)
            _audioState.value = LiveCallAudioState()
            _state.update { state ->
                LiveCallState.Ended(reason, (state as? LiveCallState.InCall)?.transcript ?: LiveCallTranscript())
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private suspend fun holdCall(
        request: LiveCallRequest,
        caller: LiveCallCaller,
        call: ActiveCall,
    ): LiveCallEndReason {
        var reason: LiveCallEndReason = LiveCallEndReason.Error(message = null)
        telecom.get().holdIncomingCall(
            callerName = caller.name,
            onAnswered = { call.answer.complete(Answer.BySystem) },
            onHangUp = { hangUp() },
        ) {
            val control = this
            coroutineScope {
                val audioControls = launch { holdAudioControls(control, call) }
                try {
                    reason = when (withTimeoutOrNull(RING_TIMEOUT) { call.answer.await() }) {
                        null -> LiveCallEndReason.Missed

                        Answer.Declined -> LiveCallEndReason.Declined

                        Answer.ByUser -> {
                            answer()
                            runSession(request, call)
                        }

                        Answer.BySystem -> runSession(request, call)
                    }
                } finally {
                    audioControls.cancel()
                    // The mute of the microphone is a state of the device, it outlives the call
                    if (_audioState.value.muted) control.setMuted(false)
                }
            }
            disconnect(reason)
        }
        return reason
    }

    /** Keeps [audioState] and the system in step, in both directions, until it is cancelled. */
    private suspend fun holdAudioControls(control: LiveCallControl, call: ActiveCall): Unit = coroutineScope {
        launch { control.muted.collect { muted -> _audioState.update { it.copy(muted = muted) } } }
        launch { control.audioOutputs.collect { outputs -> _audioState.update { it.copy(outputs = outputs) } } }
        launch { control.audioOutput.collect { output -> _audioState.update { it.copy(output = output) } } }
        launch { for (muted in call.muteRequests) control.setMuted(muted) }
        launch { for (output in call.outputRequests) control.selectAudioOutput(output) }
    }

    private suspend fun runSession(request: LiveCallRequest, call: ActiveCall): LiveCallEndReason {
        _state.value = LiveCallState.Connecting
        return session.run(
            request = request,
            hangUp = call.hangUp,
            isMuted = { _audioState.value.muted },
            onStarted = { _state.value = LiveCallState.InCall(startedAt = clock.now()) },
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
    val muteRequests = Channel<Boolean>(Channel.CONFLATED)
    val outputRequests = Channel<LiveCallAudioOutput>(Channel.CONFLATED)
}
