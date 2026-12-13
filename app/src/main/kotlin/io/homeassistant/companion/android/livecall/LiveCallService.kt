package io.homeassistant.companion.android.livecall

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.common.util.SdkVersion
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

private const val ACTION_INCOMING_CALL = "io.homeassistant.companion.android.livecall.INCOMING_CALL"
private const val ACTION_HANG_UP = "io.homeassistant.companion.android.livecall.HANG_UP"
private const val EXTRA_REQUEST = "request"

private const val NOTIFICATION_ID = 0x4C435631

/**
 * Keeps the app alive for the live call, from the first ring until the call ended, and shows
 * the notification of the call. [LiveCallManager] holds the call itself.
 */
@AndroidEntryPoint
@RequiresApi(Build.VERSION_CODES.O)
class LiveCallService : LifecycleService() {

    @Inject
    lateinit var manager: LiveCallManager

    @Inject
    lateinit var notifications: LiveCallNotifications

    private var callJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_INCOMING_CALL -> {
                val request = IntentCompat.getParcelableExtra(intent, EXTRA_REQUEST, LiveCallRequest::class.java)
                // A service that was started as a foreground service must always show a notification
                if (callJob?.isActive == true) {
                    Timber.w("Ignoring a live call, there is one already")
                    showState(manager.state.value)
                } else {
                    showState(LiveCallState.Ringing)
                    if (request != null) callJob = lifecycleScope.launch(Dispatchers.Default) { holdCall(request) }
                }
            }

            ACTION_HANG_UP -> manager.hangUp()
        }
        if (callJob?.isActive != true) stop()
        return START_NOT_STICKY
    }

    private suspend fun holdCall(request: LiveCallRequest) {
        val stateJob = lifecycleScope.launch { manager.state.collect(::showState) }
        try {
            manager.runCall(request)
        } finally {
            stateJob.cancel()
            stop()
        }
    }

    /** Shows the notification for [state]. The state of a call that ended has none. */
    private fun showState(state: LiveCallState) {
        when (state) {
            LiveCallState.Ringing -> startForeground(notifications.incomingCall(), withMicrophone = false)

            LiveCallState.Connecting,
            is LiveCallState.InCall,
            -> startForeground(notifications.ongoingCall(), withMicrophone = true)

            LiveCallState.Idle,
            is LiveCallState.Ended,
            -> Unit
        }
    }

    private fun startForeground(notification: Notification, withMicrophone: Boolean) {
        var type = 0
        if (SdkVersion.isAtLeast(Build.VERSION_CODES.Q)) {
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        }
        // The system refuses the microphone type without the permission
        val canRecord = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (withMicrophone && canRecord && SdkVersion.isAtLeast(Build.VERSION_CODES.R)) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        /** @return the Intent that starts the service, as a foreground service, for a call that rings */
        fun newIncomingCallIntent(context: Context, request: LiveCallRequest): Intent =
            Intent(context, LiveCallService::class.java)
                .setAction(ACTION_INCOMING_CALL)
                .putExtra(EXTRA_REQUEST, request)

        /** @return the Intent that declines the ringing call, or ends the call in progress */
        fun newHangUpIntent(context: Context): Intent =
            Intent(context, LiveCallService::class.java).setAction(ACTION_HANG_UP)
    }
}
