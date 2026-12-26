package com.hermes.chat

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.descendants
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hermes.chat.data.preferences.Draft
import com.hermes.chat.data.local.TranscriptArchive
import com.hermes.chat.data.local.AppDatabase
import androidx.room.Room
import java.io.ByteArrayOutputStream
import com.hermes.chat.data.remote.Connection
import com.hermes.chat.data.remote.Protocol
import com.hermes.chat.ui.HomeModel
import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.hermes.chat.quick.QuickCenter
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Dedicated .lab applicationId and localhost fixture. Never runs in the installed personal app. */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var vm: HomeModel
    private val app get() = vm.app
    private val config = Connection(lan = "http://127.0.0.1:18642", apiKey = "lab-only", allowLanHttp = true)
    private val ids = mutableSetOf<String>()

    @Before fun start() {
        ui.runOnIdle { vm = ViewModelProvider(ui.activity)[HomeModel::class.java] }
        ui.waitUntil(15000) { vm.loaded }
        assertTrue(app.packageName.endsWith(".lab"))
        runBlocking { app.api.choose(config); withContext(Dispatchers.Main) { vm.save(config); vm.open("") } }
        ui.waitUntil(15000) { app.engine.connected.value != null }
    }

    @After fun cleanup() = runBlocking {
        if (::vm.isInitialized) {
            if (app.quick.selected.enabled) app.quick.configure(false)
            ids.forEach { app.engine.stop(it) }
            withTimeoutOrNull(5000) { while (app.engine.live.value.isNotEmpty()) delay(100) }
            ids.forEach { runCatching { app.engine.delete(it) } }
            withContext(Dispatchers.Main) { vm.open("") }
        }
    }

    private fun id() = newId().also { ids.add(it) }
    private suspend fun send(cid: String, text: String) { app.engine.send(cid, Draft(text)) }
    private suspend fun messages(cid: String) = app.database.messageDao().snapshot(cid)
    private suspend fun waitFor(f: suspend () -> Boolean) = withTimeout(16000) { while (!f()) delay(75) }
    private suspend fun done(cid: String) = waitFor { cid !in app.engine.live.value }

    @Test fun isolatedConversationsRejectDoubleSendAndStop() = runBlocking {
        val slow = id()
        val fast = id()
        send(slow, "slow")
        val duplicate = runCatching { send(slow, "slow") }
        assertTrue(duplicate.isFailure)
        send(fast, "hello")
        done(fast)
        assertTrue(messages(fast).last().content.contains("你好"))
        assertEquals(2, messages(slow).size)
        assertTrue(messages(slow).last().isStreaming)
        waitFor { messages(slow).last().runId.isNotBlank() }
        app.engine.stop(slow)
        done(slow)
        assertEquals("任务已停止", messages(slow).last().failure)
        assertFalse(messages(slow).last().isStreaming)
        send(slow, "hi")
        done(slow)
        assertEquals(4, messages(slow).size)
        assertTrue(messages(slow).last().content.contains("Hermes"))
    }

    @Test fun runInterruptionAndFailedOutput() = runBlocking {
        val cid = id()
        send(cid, "drop")
        done(cid)
        val m = messages(cid)
        assertEquals(2, m.size)
        assertEquals("中断后完整取回，没有二次发送。",m.last().content)
        assertTrue(m.last().failure.isBlank())
        send(cid, "failure")
        done(cid)
        val failed = messages(cid).last()
        assertTrue(failed.failure.isNotEmpty())
        assertEquals("已收到部分结果",failed.content)
        assertFalse(failed.isStreaming)
    }

    // A server keeps working while the phone cannot read status for five attempts.
    @Test fun sleepGapContinuesTheSameTurnWithoutResending() = runBlocking {
        val cid = id()
        send(cid, "sleep-gap")
        waitFor { messages(cid).last().content == "先收到一段" }
        val original = messages(cid).last()
        assertTrue(original.runId.isNotBlank())
        withTimeout(65_000) {
            while (cid in app.engine.live.value) delay(100)
        }
        val restored = messages(cid)
        assertEquals(2, restored.size)
        assertEquals(original.id, restored.last().id)
        assertEquals(original.runId, restored.last().runId)
        assertEquals("中断后完整取回，没有二次发送。", restored.last().content)
        assertTrue(restored.last().failure.isBlank())
        assertFalse(restored.last().isStreaming)
    }

    @Test fun compatibleChatKeepsPartialAndCanSendAgain() = runBlocking {
        val cid = id()
        withContext(Dispatchers.Main) { vm.save(config.copy(protocol = Protocol.CHAT)) }
        send(cid,"abort")
        done(cid)
        val partial = messages(cid).last()
        assertEquals("普通流式", partial.content)
        assertTrue(partial.failure.isNotEmpty())
        send(cid,"hi")
        done(cid)
        assertEquals("普通流式对话成功。", messages(cid).last().content)
    }

    @Test fun approvalBoundToCorrectTask() = runBlocking {
        val cid = id()
        send(cid,"approve")
        waitFor { messages(cid).last().requestJson.isNotEmpty() }
        val m = messages(cid).last()
        assertTrue(runCatching { app.engine.answer(m,"always") }.isFailure)
        app.engine.answer(m, "once")
        done(cid)
        assertTrue(messages(cid).last().requestJson.isBlank())
        assertTrue(runCatching { app.engine.answer(m,"once") }.isFailure)
        assertEquals("测试操作已确认。",messages(cid).last().content)
    }

    @Test fun draftRestoreAndEncryptedConnection() = runBlocking {
        val first = id()
        val second = id()
        send(first,"hi")
        send(second,"hello")
        done(first); done(second)
        withContext(Dispatchers.Main) {
            vm.open(first); vm.edit("仍然在这里")
            vm.open(second); assertTrue(vm.draft.empty)
            vm.open(first); assertEquals("仍然在这里",vm.draft.text)
        }
        assertEquals(config, app.settings.connection())
        val prefs = app.getSharedPreferences("hermes_native", 0)
        val saved = prefs.getString("sealed","").orEmpty()
        assertTrue(saved.isNotBlank())
        assertFalse(saved.contains("lab-only") || saved.contains("127.0.0.1"))
        app.engine.delete(first)
        assertTrue(app.settings.draft(first).empty)
        assertTrue(messages(first).isEmpty())
        assertFalse(messages(second).isEmpty())
    }

    @Test fun encryptedBackupRestoreIsAtomicAndIdempotent() = runBlocking {
        val cid = id()
        send(cid, "hello")
        done(cid)
        val before = messages(cid)
        val bytes = ByteArrayOutputStream()
        val pass = "fixture-passphrase".toCharArray()
        val total = TranscriptArchive.backup(app.database, pass, bytes)
        val copy = bytes.toByteArray()
        assertFalse(String(copy).contains("hello"))
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).build()
        try {
            val wrong = runCatching { TranscriptArchive.restore(db,"not-the-password".toCharArray(),copy.inputStream(),"primary") }
            assertTrue(wrong.isFailure)
            assertEquals(0L,db.conversationDao().count())
            val changed = copy.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
            assertTrue(runCatching { TranscriptArchive.restore(db,pass,changed.inputStream(),"primary") }.isFailure)
            assertEquals(0L,db.conversationDao().count())
            assertEquals(total to 0,TranscriptArchive.restore(db,pass,copy.inputStream(),"primary"))
            assertEquals(0 to total,TranscriptArchive.restore(db,pass,copy.inputStream(),"primary"))
            assertEquals(before.map { it.content }, db.messageDao().snapshot(cid).map { it.content })
        } finally { db.close() }
    }

    @Test fun imageAndTextAttachmentsAreCompatibleAndKeptPrivate() = runBlocking {
        val cid = id()
        val original = java.io.File.createTempFile("image", ".png", app.cacheDir)
        val picture = java.io.File(com.hermes.chat.data.model.Attachment.directory(app), newId())
        val note = java.io.File(com.hermes.chat.data.model.Attachment.directory(app), newId())
        try {
            val bitmap = android.graphics.Bitmap.createBitmap(2500, 400, android.graphics.Bitmap.Config.ARGB_8888)
            original.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            original.appendText("fixture-private-metadata")
            bitmap.recycle()
            com.hermes.chat.data.model.Attachment.picture(original, picture, 600000)
            assertFalse(String(picture.readBytes()).contains("fixture-private-metadata"))
            val decoded = android.graphics.BitmapFactory.decodeFile(picture.absolutePath)
            assertEquals(2200, decoded.width)
            decoded.recycle()
            note.writeText("测试内容")
            val text = com.hermes.chat.data.model.Attachment("note.txt", "text/plain", note.length(), note.absolutePath)
            val img = com.hermes.chat.data.model.Attachment("photo.jpg", "image/jpeg", picture.length(), picture.absolutePath)
            app.engine.send(cid, Draft("分析", listOf(text, img)))
            done(cid)
            assertEquals("普通流式对话成功。", messages(cid).last().content)
            assertEquals(2, messages(cid).first().attachments().size)
            assertEquals("分析", messages(cid).first().content)
            send(cid, "context")
            done(cid)
            assertEquals("context-ok", messages(cid).last().content)
            app.engine.delete(cid)
            assertFalse(picture.exists())
            assertFalse(note.exists())
        } finally { original.delete(); note.delete(); picture.delete() }
        Unit
    }

    @Test fun orderStaysCorrectAfterDeviceTimeChanges() = runBlocking {
        val cid = id()
        send(cid, "hello")
        done(cid)
        val rows = messages(cid)
        val future = System.currentTimeMillis() + 999999
        app.database.messageDao().update(rows.last().copy(createdAt = future))
        send(cid, "context")
        done(cid)
        assertEquals("context-ok", messages(cid).last().content)
        assertTrue(messages(cid).last().createdAt > future)
    }

    private fun enableCard(cid: String) {
        check(app.packageName == "com.javerwu.hermes.lab")
        if (Build.VERSION.SDK_INT >= 33 && !app.quick.granted) {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        assertTrue(app.quick.granted)
        app.quick.configure(true, cid)
    }

    private fun notification() = app.quick.manager.activeNotifications.firstOrNull { it.id == QuickCenter.CARD }?.notification
    private fun action(label: String) = notification()?.actions?.firstOrNull { it.title.toString() == label }
    private suspend fun cardState(stage: String, cid: String, f: suspend () -> Boolean) {
        if (withTimeoutOrNull(13500) { while (!f()) delay(110); true } != true) {
            val n = notification()
            val m = messages(cid)
            error("stage=$stage messages=${m.size}, live=${cid in app.engine.live.value}, card=" +
                "${n?.extras?.getCharSequence(Notification.EXTRA_TITLE)} actions=${n?.actions?.map { it.title }}")
        }
    }

    private fun reply(action: Notification.Action, text: String) {
        val intent = Intent()
        RemoteInput.addResultsToIntent(action.remoteInputs, intent, Bundle().apply { putCharSequence(QuickCenter.INPUT, text) })
        action.actionIntent.send(app, 0, intent)
    }

    @Suppress("DEPRECATION")
    @Test fun composerIsVisibleCollapsedAndExpandedAndFocusIsExplicit() {
        val cid = id()
        val n = runBlocking {
            enableCard(cid)
            cardState("compose-entry", cid) { action("提问") != null }
            notification()!!
        }
        val p = app.quick.selected
        assertNotEquals(n.contentIntent, action("小窗")!!.actionIntent)
        if (Build.VERSION.SDK_INT >= 31) assertTrue(n.contentIntent.isImmutable)
        ui.runOnUiThread {
            listOf(n.contentView, n.bigContentView).forEach { layout ->
                assertNotNull(layout)
                val rendered = layout!!.apply(ui.activity, android.widget.FrameLayout(ui.activity))
                val label = rendered.findViewById<android.widget.TextView>(R.id.prompt_label)
                assertEquals("问问 Hermes…", label.text.toString())
                val field = rendered.findViewById<android.view.ViewGroup>(R.id.quick_input)
                assertSame(label, field.getChildAt(0))
                assertEquals(2, field.childCount)
                assertTrue(field.getChildAt(1) is android.widget.ImageView)
                assertTrue(field.hasOnClickListeners())
            }
            ui.activity.startActivity(app.quick.miniIntent(p, writing = true))
        }
        val input = hasContentDescription("快捷消息")
        ui.waitUntil(16000) { ui.onAllNodes(input and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(input).performTextInput("hello")
        ui.onNode(input).performImeAction()
        runBlocking {
            cardState("sent", cid) {
                messages(cid).size == 2 && cid !in app.engine.live.value && action("追问") != null
            }
            assertTrue(messages(cid).last().content.contains("你好"))
        }
        ui.onNode(input).assertIsNotFocused()
        ui.onNodeWithContentDescription("关闭小窗").performClick()
        ui.waitUntil(10000) { ui.onAllNodes(input).fetchSemanticsNodes().isEmpty() }
        ui.runOnUiThread {
            val after = notification()!!
            val rendered = after.contentView!!.apply(ui.activity, android.widget.FrameLayout(ui.activity))
            assertEquals("继续问 Hermes…", rendered.findViewById<android.widget.TextView>(R.id.prompt_label).text.toString())
            ui.activity.startActivity(app.quick.miniIntent(p))
        }
        ui.waitUntil(12000) { ui.onAllNodes(input).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(input).assertIsNotFocused()
        ui.onNodeWithContentDescription("关闭小窗").performClick()
    }

    @Test fun quickRepliesArePrivateAndPinnedAndDoNotReplay() = runBlocking {
        val cid = id()
        enableCard(cid)
        cardState("initial", cid) { action("提问") != null }
        val initial = action("提问")!!
        if (Build.VERSION.SDK_INT >= 31) assertTrue(initial.isAuthenticationRequired)
        assertEquals(Notification.VISIBILITY_SECRET, notification()!!.visibility)
        assertTrue(notification()!!.flags and Notification.FLAG_LOCAL_ONLY != 0)
        assertTrue(notification()!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
        reply(initial, "hello")
        cardState("reply", cid) { messages(cid).size == 2 && cid !in app.engine.live.value && action("追问") != null }
        assertTrue(messages(cid).last().content.contains("你好"))
        delay(700)
        val n = notification()!!
        assertTrue(n.flags and Notification.FLAG_FOREGROUND_SERVICE == 0)
        val fields = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_SUB_TEXT).map { n.extras.getCharSequence(it).toString() }
        assertFalse(fields.any { it.contains("你好") || it.contains("hello") })
        reply(initial, "stale-reply")
        delay(500)
        assertEquals(2, messages(cid).size)
        val other = id()
        send(other, "hello")
        done(other)
        assertEquals(cid, app.quick.selected.cid)
        cardState("pinned", cid) { action("追问") != null }
        val following = action("追问")!!
        reply(following, "context")
        cardState("follow-up", cid) {
            val next = action("追问")
            messages(cid).size == 4 && cid !in app.engine.live.value && next != null && next.actionIntent != following.actionIntent
        }
        assertEquals("context-ok", messages(cid).last().content)
        assertEquals(2, messages(other).size)
        val stale = action("追问")!!
        val new = action("新对话")!!.actionIntent
        new.send()
        cardState("new-chat", cid) { app.quick.selected.cid != cid && action("提问") != null }
        val fresh = app.quick.selected.cid
        new.send()
        reply(stale, "must-not-send")
        delay(450)
        assertEquals(fresh, app.quick.selected.cid)
        assertTrue(messages(app.quick.selected.cid).isEmpty())
        assertEquals(4, messages(cid).size)
        app.quick.configure(false)
        cardState("off", cid) { notification() == null }
    }

    @Test fun stopFromCardAndDoNotApproveOnLockscreen() = runBlocking {
        val cid = id()
        enableCard(cid)
        cardState("idle", cid) { action("提问") != null }
        reply(action("提问")!!, "slow")
        cardState("active", cid) { messages(cid).lastOrNull()?.runId?.isNotBlank() == true && action("停止") != null }
        assertNull(action("追问"))
        assertTrue(notification()!!.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        action("停止")!!.actionIntent.send()
        cardState("after-stop", cid) { cid !in app.engine.live.value && action("追问") != null }
        assertEquals("任务已停止", messages(cid).last().failure)
        reply(action("追问")!!, "approve")
        cardState("approval", cid) { messages(cid).last().requestJson.isNotEmpty() &&
            notification()?.extras?.getCharSequence(Notification.EXTRA_TITLE) == "需要你的确认" }
        val n = notification()!!
        assertTrue(n.actions.all { it.title.toString() in listOf("小窗", "停止") })
        assertFalse(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString().contains("echo"))
        assertEquals(Notification.VISIBILITY_SECRET, n.visibility)
        app.engine.stop(cid)
        done(cid)
    }

    private fun showFixture(prompt: String): String {
        val cid = id()
        runBlocking {
            send(cid, prompt)
            done(cid)
            assertTrue(messages(cid).last().failure.isEmpty())
            withContext(Dispatchers.Main) { vm.open(cid) }
        }
        ui.waitUntil(12000) { ui.onAllNodesWithContentDescription("新对话").fetchSemanticsNodes().isNotEmpty() }
        return cid
    }

    @Test fun toolDetailsReopenWithoutMovingLongReply() {
        val cid = showFixture("tools20long")
        val original = runBlocking { messages(cid).last() }
        assertEquals(20, original.toolCalls().size)
        val trigger = "调用了 20 次工具"
        val close = "关闭详情"
        val transcript = hasScrollToIndexAction() and hasAnyDescendant(hasText(trigger))
        ui.waitUntil(12000) { ui.onAllNodes(transcript).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(transcript).performScrollToIndex(1)
        ui.onNodeWithText(trigger).assertIsDisplayed()
        fun bodyBounds() = ui.runOnIdle {
            val body = (ui.activity.window.decorView as android.view.ViewGroup).descendants.filterIsInstance<android.widget.TextView>()
                .first { it.text.contains("清单已经整理好了") }
            val visible = android.graphics.Rect()
            assertTrue(body.isShown && body.getGlobalVisibleRect(visible) && visible.height() > 30)
            visible
        }
        val before = bodyBounds()
        val anchor = ui.onNodeWithText(trigger).fetchSemanticsNode().boundsInRoot
        repeat(3) { iteration ->
            ui.onNodeWithText(trigger).performClick()
            ui.onNodeWithContentDescription(close).assertIsDisplayed()
            if (iteration == 0) {
                val firstTab = ui.onNodeWithText("工具调用 · 20")
                val noteTab = ui.onNodeWithText("思考过程")
                val tabBounds = noteTab.fetchSemanticsNode().boundsInRoot
                ui.onAllNodesWithText("展开预览").onFirst().performClick()
                ui.onNodeWithText("收起预览").assertExists()
                noteTab.performClick()
                ui.onNodeWithText("这是仅用于界面回归的演示记录。").assertIsDisplayed()
                assertEquals(tabBounds, noteTab.fetchSemanticsNode().boundsInRoot)
                firstTab.performClick()
                ui.onNodeWithText("收起预览").assertExists()
            }
            ui.onNodeWithTag("tool-records").performScrollToIndex(19)
            val finalPreview = ui.onNodeWithText("样例 20 · 本地测试数据", substring = true)
            finalPreview.assertIsDisplayed()
            val listBounds = ui.onNodeWithTag("tool-records").getUnclippedBoundsInRoot()
            val previewBounds = finalPreview.getUnclippedBoundsInRoot()
            assertTrue(previewBounds.top >= listBounds.top && previewBounds.bottom <= listBounds.bottom)
            if (iteration == 0) {
                val lastPosition = finalPreview.fetchSemanticsNode().boundsInRoot
                ui.onNodeWithText("思考过程").performClick()
                ui.onNodeWithText("工具调用 · 20").performClick()
                assertEquals(lastPosition, finalPreview.fetchSemanticsNode().boundsInRoot)
            }
            if (iteration == 1) androidx.test.espresso.Espresso.pressBack()
            else ui.onNodeWithContentDescription(close).performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithContentDescription(close).fetchSemanticsNodes().isEmpty() }
            ui.onNodeWithText(trigger).assertIsDisplayed()
            assertEquals(anchor, ui.onNodeWithText(trigger).fetchSemanticsNode().boundsInRoot)
            assertEquals(before, bodyBounds())
        }
        assertEquals(original, runBlocking { messages(cid).last() })
    }

    @Test fun reasoningOnlyAndConversationSwitchDismissDetails() {
        showFixture("note-only")
        ui.waitUntil(8000) { ui.onAllNodesWithText("思考过程").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("思考过程").performClick()
        ui.onNodeWithText("这是仅用于界面回归的演示记录。").assertIsDisplayed()
        ui.runOnIdle { vm.open("") }
        ui.waitUntil(6000) { ui.onAllNodesWithContentDescription("关闭详情").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("这是仅用于界面回归的演示记录。").assertDoesNotExist()
    }

    @Test fun composeSmokeAndSearch() {
        ui.onNodeWithContentDescription("消息输入框").performTextInput("hello")
        ui.onNodeWithContentDescription("发送").performClick()
        ui.waitUntil(16000) { vm.id.isNotEmpty() && vm.id !in app.engine.live.value && !vm.sending }
        val cid = vm.id
        ids.add(cid)
        assertEquals(2, runBlocking { messages(cid).size })
        ui.onNodeWithContentDescription("历史对话").performClick()
        ui.onNodeWithText("搜索标题和消息").assertIsDisplayed().performClick()
        ui.onNode(hasSetTextAction() and isFocused()).performTextInput("hello")
        ui.waitUntil(8000) { ui.onAllNodesWithText("消息").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("清空搜索").performClick()
        ui.onNodeWithContentDescription("收起侧栏").performClick()
        ui.onNodeWithContentDescription("新对话").performClick()
        ui.waitUntil(5000) { vm.id.isEmpty() }
    }
}
