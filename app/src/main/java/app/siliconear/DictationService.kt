package app.siliconear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * A microphone foreground service while SiliconEar's own voice keyboard or dictation dialog records.
 *
 * Android lets an app use the microphone only while it is visible or runs such a service. Without it a
 * dictation ended as soon as the screen went off (its window disappears). The notification shows that the
 * microphone is on and has a Stop button, which ends the dictation and transcribes what was said.
 *
 * It is started while the keyboard or dialog is on screen (a visible app may start it) and stopped as soon as
 * the dictation ends. Only one dictation runs at a time: [start] replaces the previous owner's stop action.
 */
class DictationService : Service() {
    companion object {
        private const val CHANNEL = "dictation"
        private const val ID = 10
        private const val ACTION_STOP = "app.siliconear.action.STOP_DICTATION"

        private val main = Handler(Looper.getMainLooper())
        @Volatile private var onStop: (() -> Unit)? = null

        /** A dictation starts; [stop] ends it from the notification (called on the main thread). */
        fun start(c: Context, stop: () -> Unit) {
            onStop = stop
            runCatching { c.startForegroundService(Intent(c, DictationService::class.java)) }
                .onFailure { AppLog.w("dictation: can't start the microphone service: ${it.message}") }
        }

        /** The dictation started with [stop] has ended. */
        fun stop(c: Context, stop: () -> Unit) {
            if (onStop !== stop) return // a newer dictation owns the service
            onStop = null
            c.stopService(Intent(c, DictationService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            main.post { onStop?.invoke() }
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dict_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val stop = PendingIntent.getService(this, 0, Intent(this, DictationService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.dict_title))
            .setContentText(getString(R.string.dict_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.dict_stop), stop).build())
            .build()
        // Started while the keyboard or dialog is visible, so the microphone type is allowed. If it isn't (the
        // window was already gone), the dictation still runs while the screen is on.
        runCatching { startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
            .onFailure { AppLog.w("dictation: microphone service refused: ${it.message}"); stopSelf() }
        if (onStop == null) stopSelf() // the dictation ended before the service started
        return START_NOT_STICKY
    }
}
