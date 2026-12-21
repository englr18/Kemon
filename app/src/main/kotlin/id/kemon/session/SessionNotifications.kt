package id.kemon.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import id.kemon.MainActivity
import id.kemon.R

/**
 * FR-04: the Session's notification presentation. Split from the service so
 * the service owns the Session and reconnect loop, and this owns nothing but
 * the tray surface: one channel, one notification, a Stop action.
 */
internal object SessionNotifications {
    const val CHANNEL_ID = "kemon_session"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.session_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    fun build(context: Context, status: SessionStatus, connectedHost: String?): Notification {
        val text = when (status) {
            SessionStatus.Idle, SessionStatus.Waiting ->
                context.getString(R.string.session_notification_waiting)
            SessionStatus.Reconnecting ->
                context.getString(R.string.session_notification_reconnecting)
            SessionStatus.Connected ->
                context.getString(R.string.session_notification_connected, connectedHost ?: "")
        }
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            context,
            1,
            Intent(context, SessionService::class.java).setAction(SessionService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.session_action_stop), stop)
            .setOnlyAlertOnce(true)
            .build()
    }

    fun update(context: Context, status: SessionStatus, connectedHost: String?) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(SessionService.NOTIFICATION_ID, build(context, status, connectedHost))
    }
}
