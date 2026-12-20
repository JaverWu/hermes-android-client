package com.hermes.chat

import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.hermes.chat.quick.QuickCenter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/** The idle shortcut is a normal notification. Only an actual turn owns a foreground service. */
class ReplyService : Service() {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private val app get() = application as HermesApplication

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val quick = app.quick
        try {
            if (watcher == null) startForeground(QuickCenter.CARD, quick.foreground())
        } catch (_: RuntimeException) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        watcher?.cancel()
        watcher = main.launch {
            app.engine.live.collectLatest { tasks ->
                if (tasks.isEmpty()) {
                    delay(180)
                    if (app.engine.live.value.isNotEmpty()) return@collectLatest
                    stopForeground(if (quick.selected.enabled && quick.granted) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
                    watcher = null
                    quick.refresh()
                    stopSelfResult(startId)
                } else {
                    while (isActive) {
                        if (quick.selected.enabled) quick.refresh()
                        delay(1350)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.engine.pauseAll()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        main.cancel()
        app.quick.refresh()
        super.onDestroy()
    }
    companion object {
        fun begin(app: HermesApplication) {
            runCatching { ContextCompat.startForegroundService(app, Intent(app, ReplyService::class.java)) }
        }
    }
}
