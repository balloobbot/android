package io.homeassistant.companion.android.livecall

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import javax.inject.Inject
import kotlin.time.Instant

/** Size in pixels of the avatar bitmap, and the space around the logo that keeps it inside a round mask. */
private const val LOGO_ICON_SIZE = 256
private const val LOGO_ICON_INSET = 72

private const val CHANNEL_INCOMING = "live_call_incoming"
private const val CHANNEL_ONGOING = "live_call_ongoing"

private const val REQUEST_OPEN = 0
private const val REQUEST_ANSWER = 1
private const val REQUEST_HANG_UP = 2

/** Notifications of the live call, in the call style of the system. */
@RequiresApi(Build.VERSION_CODES.O)
class LiveCallNotifications @Inject constructor(@ApplicationContext private val context: Context) {

    private fun person(caller: LiveCallCaller): Person = Person.Builder()
        .setName(caller.name)
        .setIcon(logoIcon)
        .setImportant(true)
        .build()

    /** The Home Assistant logo on white, with room around it for the mask of an avatar. */
    private val logoIcon: IconCompat by lazy {
        val bitmap = createBitmap(LOGO_ICON_SIZE, LOGO_ICON_SIZE)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        ContextCompat.getDrawable(context, R.drawable.app_icon_launch)?.run {
            val end = LOGO_ICON_SIZE - LOGO_ICON_INSET
            setBounds(LOGO_ICON_INSET, LOGO_ICON_INSET, end, end)
            draw(canvas)
        }
        IconCompat.createWithAdaptiveBitmap(bitmap)
    }

    /** @return [status] for the text of the notification, with the location of [caller] when it is known */
    private fun contentText(caller: LiveCallCaller, @StringRes status: Int): String {
        val text = context.getString(status)
        return caller.location?.let { context.getString(commonR.string.live_call_location_and_status, it, text) }
            ?: text
    }

    /** The call from [caller] rings: the notification has the ringtone, and answer and decline actions. */
    fun incomingCall(caller: LiveCallCaller): Notification {
        createChannels()
        return NotificationCompat.Builder(context, CHANNEL_INCOMING)
            .setSmallIcon(commonR.drawable.ic_stat_ic_notification)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    person(caller),
                    hangUpIntent(),
                    activityIntent(REQUEST_ANSWER, LiveCallActivity.newAnswerIntent(context)),
                ),
            )
            .setContentText(contentText(caller, commonR.string.live_call_incoming))
            .setContentIntent(activityIntent(REQUEST_OPEN, LiveCallActivity.newIntent(context)))
            // Shows the call screen when the device is locked
            .setFullScreenIntent(activityIntent(REQUEST_OPEN, LiveCallActivity.newIntent(context)), true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .build()
            // The ringtone repeats until the user answers or declines
            .apply { flags = flags or Notification.FLAG_INSISTENT }
    }

    /**
     * The call from [caller] is answered: the notification has a hang up action.
     *
     * @param startedAt the start of the call for the duration timer, null while the call connects
     */
    fun ongoingCall(caller: LiveCallCaller, startedAt: Instant?): Notification {
        createChannels()
        return NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(commonR.drawable.ic_stat_ic_notification)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(person(caller), hangUpIntent()))
            .setContentText(contentText(caller, commonR.string.live_call_ongoing))
            .setContentIntent(activityIntent(REQUEST_OPEN, LiveCallActivity.newIntent(context)))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .apply {
                if (startedAt != null) {
                    setWhen(startedAt.toEpochMilliseconds())
                    setUsesChronometer(true)
                }
            }
            .build()
    }

    private fun createChannels() {
        val incoming = NotificationChannelCompat
            .Builder(CHANNEL_INCOMING, NotificationManagerCompat.IMPORTANCE_HIGH)
            .setName(context.getString(commonR.string.live_call_channel_incoming))
            // The system does not ring for a call that an app manages: the channel does
            .setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setVibrationEnabled(true)
            .build()
        val ongoing = NotificationChannelCompat
            .Builder(CHANNEL_ONGOING, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName(context.getString(commonR.string.live_call_channel_ongoing))
            .setSound(null, null)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannelsCompat(listOf(incoming, ongoing))
    }

    private fun activityIntent(requestCode: Int, intent: Intent): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun hangUpIntent(): PendingIntent = PendingIntent.getService(
        context,
        REQUEST_HANG_UP,
        LiveCallService.newHangUpIntent(context),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
