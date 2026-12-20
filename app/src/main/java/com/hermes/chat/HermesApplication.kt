package com.hermes.chat

import android.app.Application
import com.hermes.chat.data.local.AppDatabase
import com.hermes.chat.data.local.LegacyImporter
import com.hermes.chat.data.preferences.SettingsRepository
import com.hermes.chat.data.remote.HermesApi
import kotlinx.coroutines.*

class HermesApplication : Application() {
    val database by lazy { AppDatabase.build(this) }
    val settings by lazy { SettingsRepository(this) }
    val quick by lazy { com.hermes.chat.quick.QuickCenter(this) }
    val api by lazy { HermesApi() }
    val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val engine by lazy { ChatEngine(this) }
    @Volatile var visible = false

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
