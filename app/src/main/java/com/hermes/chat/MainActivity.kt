package com.hermes.chat

import android.app.NotificationManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import com.hermes.chat.ui.*
import java.io.FileDescriptor
import java.io.PrintWriter

class MainActivity : ComponentActivity() {
    private val model: HomeModel by viewModels()
    private val hermes get() = application as HermesApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        protect(true)
        if (savedInstanceState == null) model.fromNotification(intent)
        setContent {
            val private = !model.loaded || model.appearance.privateScreen || model.page == Page.CONNECT
            val awake = model.appearance.keepAwake && model.page == Page.CHAT
            DisposableEffect(private, awake) {
                protect(private)
                if (awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { }
            }
            HermesTheme(model.appearance.mode) { Home(model) }
        }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        model.fromNotification(intent)
    }
    private fun protect(enable: Boolean) {
        if (enable && !BuildConfig.DEBUG) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    /** Optional ADB smoke check. Deliberately excludes addresses, tokens, counts, and user text. */
    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        if (args?.contains("hermes-status") != true) {
            super.dump(prefix, fd, writer, args)
            return
        }
        val status = when {
            model.bootIssue -> "import-error"
            !model.loaded -> "loading"
            !model.cfg.configured -> "unconfigured"
            model.engine.connected.value != null -> model.engine.connected.value?.endpoint?.route?.name
            model.connection.checking -> "checking"
            else -> model.connection.diagnostic.ifBlank { "offline" }
        }
        val migration = if (model.receipt.isNotBlank()) "verified" else "none"
        writer.println("HermesCheck status=$status migration=$migration page=${model.page.name}")
    }

    override fun onStart() {
        super.onStart()
        hermes.visible = true
        getSystemService(NotificationManager::class.java).cancel(1432)
        model.onForeground()
    }
    override fun onResume() {
        super.onResume()
        hermes.onChatVisible()
    }
    override fun onStop() {
        hermes.visible = false
        super.onStop()
    }
}
