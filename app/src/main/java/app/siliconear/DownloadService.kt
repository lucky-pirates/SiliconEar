package app.siliconear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import app.siliconear.model.Downloads
import app.siliconear.model.ModelStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Model download as a foreground service: it keeps running when the user closes the app and shows
 * the progress in a notification. The download itself is in [Downloads].
 */
class DownloadService : Service() {
    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 1
        private const val EXTRA_MODEL = "model"

        fun start(c: Context, modelId: String) {
            c.startForegroundService(Intent(c, DownloadService::class.java).putExtra(EXTRA_MODEL, modelId))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_MODEL)
        val m = id?.let { mid -> ModelStore.catalog(this).firstOrNull { it.id == mid } }
        channel()
        startForeground(ID, notification(getString(R.string.dl_title, m?.name ?: ""), null, 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (m == null || running) {
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        running = true
        scope.launch {
            Downloads.state.collectLatest { s ->
                val nm = getSystemService(NotificationManager::class.java)
                when (s) {
                    is Downloads.State.Running -> nm.notify(ID, notification(getString(R.string.dl_title, s.name),
                        if (s.verifying) getString(R.string.dl_verifying) else "${s.done / 1_000_000} / ${s.total / 1_000_000} MB",
                        s.done, s.total))
                    else -> {}
                }
            }
        }
        Thread({
            Downloads.run(applicationContext, m)
            Installer.revision.value++
            scope.launch {
                running = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                val s = Downloads.state.value
                val nm = getSystemService(NotificationManager::class.java)
                when (s) {
                    is Downloads.State.Done -> nm.notify(ID + 1, notification(getString(R.string.dl_done, s.name), null, 0, 0, ongoing = false))
                    is Downloads.State.Failed -> nm.notify(ID + 1, notification(getString(R.string.dl_failed, m.name), s.message, 0, 0, ongoing = false))
                    else -> {}
                }
                stopSelf()
            }
        }, "siliconear-download").start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun notification(title: String, text: String?, done: Long, total: Long, ongoing: Boolean = true): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .apply { if (text != null) setContentText(text) }
            .setContentIntent(open)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .apply { if (ongoing && total > 0) setProgress(1000, (done * 1000 / total).toInt(), false) else if (ongoing) setProgress(0, 0, true) }
            .build()
    }
}
