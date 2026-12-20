package com.hermes.chat

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.hermes.chat.quick.QuickCenter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal enum class ReplyServiceState { IDLE, REQUESTED, ACTIVE, RESTRICTED }

/** Only user-initiated work owns this service. An idle shortcut never keeps a process awake. */
class ReplyService : Service() {
    private enum class Phase { IDLE, WAITING, RECEIVING }
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as HermesApplication
    private var lastStart = 0
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val network = object : ConnectivityManager.NetworkCallback() {
        private var current: Network? = null
        private var blocked = false
        override fun onAvailable(network: Network) {
            val replaced = current != null && network != current
            current = network
            app.engine.networkChanged(replaced)
        }
        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            app.engine.networkChanged(true)
        }
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            if (network != current) return
            val resumed = this.blocked && !blocked
            this.blocked = blocked
            if (resumed) app.engine.networkChanged(true)
        }
    }
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT ||
                (intent.action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED &&
                    !getSystemService(PowerManager::class.java).isDeviceIdleMode)) {
                // The socket can appear healthy until its next read timeout. Check the
                // existing run now, even when the screen was locked only briefly.
                app.engine.networkChanged(true)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { connectivity.registerDefaultNetworkCallback(network) }
        runCatching {
            ContextCompat.registerReceiver(this, unlocked, IntentFilter(Intent.ACTION_USER_PRESENT).apply {
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (watcher != null) return START_STICKY
        val quick = app.quick
        try {
            startForeground(QuickCenter.CARD, quick.foreground())
        } catch (_: RuntimeException) {
            app.replyService.value = ReplyServiceState.RESTRICTED
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        app.replyService.value = ReplyServiceState.ACTIVE
        setReceiving(true)
        watcher = main.launch {
            // A sticky restart may deliver a null intent to a process with no Activity.
            // Boot only reads already recorded run IDs. It never submits a prompt.
            app.boot.await()
            combine(app.engine.live, app.engine.preparing) { tasks, opening ->
                when {
                    opening > 0 || tasks.values.any { it.keepCpu } -> Phase.RECEIVING
                    tasks.isNotEmpty() -> Phase.WAITING
                    else -> Phase.IDLE
                }
            }.distinctUntilChanged().collectLatest { phase ->
                setReceiving(phase == Phase.RECEIVING)
                if (phase == Phase.IDLE) {
                    delay(350)
                    if (app.engine.live.value.isNotEmpty() || app.engine.preparing.value != 0) return@collectLatest
                    finishService()
                } else {
                    while (isActive) {
                        if (quick.selected.enabled) quick.refresh()
                        delay(if (phase == Phase.RECEIVING) 1350L else 9000L)
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun setReceiving(active: Boolean) {
        if (!active) {
            val held = wakeLock
            wakeLock = null
            runCatching { if (held != null && held.isHeld) held.release() }
        } else if (wakeLock == null) {
            // A single bounded CPU lease per active period, never renewed by incoming tokens.
            // Do not light the display, keep the Wi-Fi radio at high power, or hold for approval.
            wakeLock = runCatching {
                getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "com.javerwu.hermes:Reply")
                    .apply { setReferenceCounted(false); acquire(10 * 60_000L) }
            }.getOrNull()
        }
    }

    private fun finishService() {
        setReceiving(false)
        val quick = app.quick
        stopForeground(if (quick.selected.enabled && quick.granted) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        watcher?.cancel()
        watcher = null
        app.replyService.compareAndSet(ReplyServiceState.ACTIVE, ReplyServiceState.IDLE)
        quick.refresh()
        stopSelfResult(lastStart)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        app.replyService.value = ReplyServiceState.RESTRICTED
        app.engine.pauseAll()
        finishService()
    }

    override fun onDestroy() {
        main.cancel()
        setReceiving(false)
        runCatching { connectivity.unregisterNetworkCallback(network) }
        runCatching { unregisterReceiver(unlocked) }
        app.replyService.compareAndSet(ReplyServiceState.ACTIVE, ReplyServiceState.IDLE)
        app.quick.refresh()
        super.onDestroy()
    }

    companion object {
        @Synchronized
        fun begin(app: HermesApplication) {
            val state = app.replyService
            if (state.value == ReplyServiceState.ACTIVE || state.value == ReplyServiceState.REQUESTED) return
            state.value = ReplyServiceState.REQUESTED
            try {
                ContextCompat.startForegroundService(app, Intent(app, ReplyService::class.java))
            } catch (_: RuntimeException) {
                state.compareAndSet(ReplyServiceState.REQUESTED, ReplyServiceState.RESTRICTED)
            }
        }
    }
}
