package com.hermes.chat.data.local

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.Xml
import androidx.room.withTransaction
import com.hermes.chat.data.model.Attachment
import com.hermes.chat.data.preferences.*
import com.hermes.chat.data.remote.*
import org.xmlpull.v1.XmlPullParser
import java.io.File

/**
 * One-time import from a device-private, user-authorized snapshot. There is no exported import
 * receiver, external storage access, or network call here. Open the *copy* with its WAL present.
 * v1.0.6 wasn't published as source; project columns by name instead of adopting its Room identity.
 */
class LegacyImporter(private val context: Context, private val db: AppDatabase, private val settings: SettingsRepository) {
    private val stage = File(context.noBackupFilesDir, "legacy")
    private val files = File(stage, "files/hermes_attachments")

    suspend fun importIfPresent() {
        if (!File(stage, "ready").isFile) return
        if (settings.migration.isNotEmpty()) {
            stage.deleteRecursively()
            return
        }
        val config = prefs(File(stage, "shared_prefs/hermes_settings.xml"))
        val url = config["base_url"].orEmpty().trim()
        val lan = !url.startsWith("https://", true)
        val conn = Connection(lan = if (lan) url else "", tunnel = if (!lan) url else "",
            apiKey = config["api_key"].orEmpty().trim(),
            model = config["model"].orEmpty().takeUnless { it == "hermes-agent" }.orEmpty(),
            prompt = config["system_prompt"].orEmpty(), allowLanHttp = lan)
        val database = File(stage, "databases/hermes_chat.db")
        check(database.isFile)
        var chats = 0L
        var messages = 0L
        val id = config["last_conversation_id"].orEmpty()
        SQLiteDatabase.openDatabase(database.path, null,
            SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { legacy ->
            legacy.rawQuery("PRAGMA quick_check", null).use { check(it.moveToFirst() && it.getString(0) == "ok") }
            db.withTransaction {
                legacy.rawQuery("SELECT * FROM conversations ORDER BY rowid", null).use { c ->
                    while (c.moveToNext()) {
                        val cid = c.text("id")
                        check(cid.isNotEmpty())
                        db.conversationDao().insert(ConversationEntity(cid, c.text("title"), c.num("createdAt"),
                            c.num("updatedAt"), c.num("pinned") != 0L, server = settings.server))
                        chats++
                    }
                }
                legacy.rawQuery("SELECT * FROM messages ORDER BY rowid", null).use { c ->
                    while (c.moveToNext()) {
                        val msgId = c.text("id")
                        val cid = c.text("conversationId")
                        check(msgId.isNotEmpty() && cid.isNotEmpty())
                        val attachments = Attachment.listFromJson(c.text("attachmentsJson")).map(::migrateFile)
                        val interrupted = c.num("isStreaming") != 0L
                        db.messageDao().insert(MessageEntity(
                            msgId, cid, c.text("role"), c.text("content"), c.num("createdAt"),
                            c.text("type"), c.text("optionsJson"), c.text("approvalTitle"), c.text("approvalDetail"),
                            MessageEntity.STATUS_RESOLVED, c.text("reasoning"), c.text("toolCallsJson"),
                            false, Attachment.listToJson(attachments), failure = if (interrupted) "旧版会话已中断" else ""
                        ))
                        messages++
                    }
                }
                check(db.conversationDao().count() == chats && db.messageDao().count() == messages)
            }
        }
        settings.save(conn)
        config.filterKeys { it.startsWith("draft_") }.forEach { (k, v) ->
            settings.setDraft(k.removePrefix("draft_"), Draft(v))
        }
        settings.appearance = Appearance(mode = config["night_mode"] ?: "system")
        settings.current = id.takeIf { it.isNotEmpty() && db.conversationDao().getById(it) != null }.orEmpty()
        settings.migration = "已迁移 $chats 个对话 · $messages 条消息"
        stage.deleteRecursively()
    }

    private fun migrateFile(a: Attachment): Attachment {
        val name = File(a.path).name
        val from = File(files, name)
        if (!from.isFile || from.canonicalFile.parentFile != files.canonicalFile) return a.copy(path = "")
        val dest = File(Attachment.directory(context), name)
        from.copyTo(dest, overwrite = true)
        return a.copy(path = dest.absolutePath)
    }

    private fun Cursor.text(name: String) = getColumnIndex(name).let { if (it < 0 || isNull(it)) "" else getString(it) }
    private fun Cursor.num(name: String) = getColumnIndex(name).let { if (it < 0 || isNull(it)) 0L else getLong(it) }

    private fun prefs(file: File): Map<String, String> = buildMap {
        file.inputStream().use { stream ->
            val parser = Xml.newPullParser().apply { setInput(stream, "UTF-8") }
            while (parser.next() != XmlPullParser.END_DOCUMENT) {
                if (parser.eventType != XmlPullParser.START_TAG || parser.name != "string") continue
                val key = parser.getAttributeValue(null, "name") ?: continue
                if (key in setOf("base_url", "api_key", "model", "system_prompt", "last_conversation_id", "night_mode")
                    || key.startsWith("draft_")) put(key, parser.nextText())
            }
        }
    }
}
