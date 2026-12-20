package com.hermes.chat.quick

import android.app.KeyguardManager
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.hermes.chat.HermesApplication
import com.hermes.chat.ReplyService
import com.hermes.chat.data.preferences.Draft
import com.hermes.chat.data.remote.Problem
import kotlinx.coroutines.launch

/** Private, explicit PendingIntent receiver. No broadcast can approve a tool or rerun a task. */
class QuickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as HermesApplication
        // A reply received while unlocked is already a user action. Boot and disk IO
        // may take long enough for the user to have pressed the power button by then.
        val lock = app.getSystemService(KeyguardManager::class.java)
        val receivedLocked = lock.isDeviceLocked || lock.isKeyguardLocked
        if (!receivedLocked && intent.action == QuickCenter.REPLY &&
            app.quick.valid(intent) && app.quick.granted) ReplyService.begin(app)
        val pending = goAsync()
        app.workers.launch {
            try {
                if (app.boot.await().isFailure) return@launch
                val center = app.quick
                val p = center.selected
                if (!center.valid(intent, p) || !center.granted) return@launch
                if (receivedLocked) {
                    center.update("请先解锁再发送，本次没有发出")
                    return@launch
                }
                val anchor = intent.getStringExtra(QuickCenter.ANCHOR) ?: return@launch
                when (intent.action) {
                    QuickCenter.STOP -> app.engine.stop(p.cid, anchor)
                    QuickCenter.NEW -> {
                        // Starting an empty thread sends nothing and preserves the old one. The
                        // binding generation (rather than an individual token update) guards this.
                        if (center.valid(intent) && p.cid !in app.engine.live.value) center.newChat()
                    }
                    QuickCenter.REPLY -> {
                        val raw = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(QuickCenter.INPUT)?.toString()
                        val content = raw?.trim().orEmpty()
                        if (content.isBlank() || content.length > 64000) {
                            center.update("输入为空或内容过长，本次没有发出")
                            return@launch
                        }
                        app.engine.send(p.cid, Draft(content), expectedLast = anchor, generation = p.generation)
                    }
                }
                center.refresh()
            } catch (e: Exception) {
                app.quick.update(if (e is Problem) e.human else "暂时无法发送，请打开 Hermes 查看")
            } finally {
                pending.finish()
            }
        }
    }
}

/** Recreate only the user-pinned, idle card. No keep-alive process or automatic chat on reboot. */
class RestoreQuickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val app = context.applicationContext as HermesApplication
        val p = app.quick.selected
        if (!p.enabled || !app.quick.granted) return
        val result = goAsync()
        app.workers.launch {
            try { app.quick.update() } finally { result.finish() }
        }
    }
}
