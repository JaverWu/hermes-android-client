package com.hermes.chat

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** Only active while a response is in progress. Notification text never includes the user's data. */
class ReplyService : Service() {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel(this)
        try {
            startForeground(1431, notice(this, "正在接收回复", true))
        } catch (_: RuntimeException) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        watcher?.cancel()
        watcher = main.launch {
            (application as HermesApplication).engine.live.collectLatest {
                if (it.isEmpty()) {
                    delay(550)
                    stopSelfResult(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as HermesApplication).engine.pauseAll()
        stopSelf()
    }
    override fun onDestroy() {
        main.cancel()
        super.onDestroy()
    }
    companion object {
        private const val CHANNEL = "hermes_replies"
        private fun channel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "对话状态", NotificationManager.IMPORTANCE_LOW))
        }

        private fun notice(context: Context, text: String, ongoing: Boolean): Notification {
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_status).setContentTitle("Hermes").setContentText(text)
                .setContentIntent(open).setOngoing(ongoing).setAutoCancel(!ongoing).setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).build()
        }

        fun begin(app: HermesApplication) {
            runCatching { ContextCompat.startForegroundService(app, Intent(app, ReplyService::class.java)) }
        }

        fun notify(app: HermesApplication, text: String) {
            if (app.visible || !app.settings.appearance.notifications) return
            if (Build.VERSION.SDK_INT >= 33 &&
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            runCatching {
                channel(app)
                app.getSystemService(NotificationManager::class.java).notify(1432, notice(app, text, false))
            }
        }
    }
}
