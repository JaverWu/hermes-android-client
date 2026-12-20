package com.hermes.chat.quick

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hermes.chat.HermesApplication
import com.hermes.chat.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine

/** Optional Quick Settings entry. No overlay or private OEM API. */
class HermesTile : TileService() {
    private val app get() = application as HermesApplication
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch {
            combine(app.quick.state, app.engine.live) { p, tasks -> p to tasks[p.cid] }.collect { (p, turn) ->
                val tile = qsTile ?: return@collect
                tile.label = "问 Hermes"
                tile.state = if (turn != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                tile.subtitle = when {
                    !p.enabled -> "设置快捷对话"
                    turn != null -> turn.safeLabel()
                    else -> "输入消息"
                }
                tile.contentDescription = "问 Hermes，" + tile.subtitle
                runCatching { tile.updateTile() }
            }
        }
    }
    override fun onStopListening() { listening?.cancel(); super.onStopListening() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { showWindow() } else showWindow()
    }
    private fun showWindow() {
        val p = app.quick.selected
        val intent = if (p.enabled) {
            app.quick.refresh()
            app.quick.miniIntent(p, writing = app.engine.live.value[p.cid] == null)
        } else Intent(this, MainActivity::class.java).setAction(SETUP)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 77, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else openBeforeAndroid14(intent)
    }

    // The PendingIntent overload was added in API 34. This branch is only reachable on 29–33.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openBeforeAndroid14(intent: Intent) {
        if (Build.VERSION.SDK_INT < 34) startActivityAndCollapse(intent)
    }

    companion object { const val SETUP = "hermes.quick.SETUP" }
}
