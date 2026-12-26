package com.hermes.chat

import android.app.Application
import com.hermes.chat.data.local.AppDatabase
import com.hermes.chat.data.local.LegacyImporter
import com.hermes.chat.data.preferences.SettingsRepository
import com.hermes.chat.data.remote.HermesApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class HermesApplication : Application() {
    val database by lazy { AppDatabase.build(this) }
    val settings by lazy { SettingsRepository(this) }
    val quick by lazy { com.hermes.chat.quick.QuickCenter(this) }
    val api by lazy {
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        HermesApi(network = { cm.activeNetwork?.networkHandle ?: 0L })
    }
    val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val engine by lazy { ChatEngine(this) }
    internal val replyService = MutableStateFlow(ReplyServiceState.IDLE)
    @Volatile var visible = false

    /** Both the full activity and the notification window can be the returning UI. */
    fun onChatVisible() {
        workers.launch {
            if (boot.await().isSuccess) engine.foreground()
        }
    }

    val boot by lazy {
        workers.async {
            runCatching {
                LegacyImporter(this@HermesApplication, database, settings).importIfPresent()
                database.conversationDao().count()
                engine.recover()
                if (quick.selected.enabled) quick.refresh()
            }
        }
    }
}
