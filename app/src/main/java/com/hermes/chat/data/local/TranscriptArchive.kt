package com.hermes.chat.data.local

import androidx.room.withTransaction
import com.hermes.chat.data.remote.Problem
import org.json.JSONObject
import java.io.*
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * A portable, password-protected transcript snapshot, independent of the device's Keystore.
 * The authenticated payload contains no settings, account data, file paths or executable prompts.
 * Each logical line is a single JSON object. Verify the whole payload before parsing/importing.
 */
internal object TranscriptArchive {
    private val version = "HERMES-TEXT-1\n".toByteArray()
    private const val LIMIT = 16 * 1024 * 1024
    private const val ITERATIONS = 600_000

    private fun cipher(mode: Int, pass: CharArray, salt: ByteArray, iv: ByteArray): Cipher {
        val spec = PBEKeySpec(pass, salt, ITERATIONS, 256)
        val bytes = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        val key = try { SecretKeySpec(bytes, "AES") } finally { bytes.fill(0) }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, iv))
            updateAAD(version)
        }
    }

    fun encrypt(plain: ByteArray, pass: CharArray, out: OutputStream) {
        require(pass.size >= 8 && plain.size <= LIMIT)
        val random = SecureRandom()
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val encrypted = cipher(Cipher.ENCRYPT_MODE, pass, salt, iv).doFinal(plain)
        out.write(version); out.write(salt); out.write(iv); out.write(encrypted)
        out.flush()
    }

    fun decrypt(input: InputStream, pass: CharArray): ByteArray {
        try {
            val data = DataInputStream(input)
            val header = ByteArray(version.size).also(data::readFully)
            if (!header.contentEquals(version)) throw Problem("请选择 Hermes 加密备份文件")
            val salt = ByteArray(16).also(data::readFully)
            val iv = ByteArray(12).also(data::readFully)
            val payload = ByteArrayOutputStream()
            val buffer = ByteArray(32768)
            while (true) {
                val n = data.read(buffer)
                if (n < 0) break
                if (payload.size() + n > LIMIT + 16) throw Problem("备份超过 16 MB，未导入")
                payload.write(buffer, 0, n)
            }
            return cipher(Cipher.DECRYPT_MODE, pass, salt, iv).doFinal(payload.toByteArray())
        } catch (e: Problem) { throw e }
        catch (_: Exception) { throw Problem("密码不正确或备份已损坏，未修改现有对话") }
    }

    suspend fun backup(db: AppDatabase, pass: CharArray, output: OutputStream): Int {
        val buffer = ByteArrayOutputStream()
        fun write(item: JSONObject) {
            val line = item.toString().toByteArray()
            if (line.size + buffer.size() + 1 > LIMIT) throw Problem("对话正文超过 16 MB，请分对话导出")
            buffer.write(line)
            buffer.write(10)
        }
        val count = db.withTransaction {
            val conversations = db.conversationDao().snapshot()
            if (conversations.isEmpty()) throw Problem("还没有可备份的对话")
            for (c in conversations) {
                write(JSONObject().put("kind", "chat").put("id", c.id).put("title", c.title)
                    .put("created", c.createdAt).put("updated", c.updatedAt).put("pinned", c.pinned))
                for (m in db.messageDao().snapshot(c.id)) {
                    val text = buildString {
                        append(m.content)
                        if (m.role == "approval") append("\n" + m.approvalTitle + "\n" + m.approvalDetail)
                        for (a in m.attachments()) append("\n[附件] " + a.name)
                    }
                    write(JSONObject().put("kind", "message").put("id", m.id).put("role", m.role)
                        .put("text", text).put("created", m.createdAt)
                        .put("failure", if (m.isStreaming) "备份时回复未完成" else m.failure))
                }
            }
            conversations.size
        }
        val data = buffer.toByteArray()
        try { encrypt(data, pass, output) } finally { data.fill(0) }
        return count
    }

    suspend fun restore(db: AppDatabase, pass: CharArray, input: InputStream, server: String): Pair<Int, Int> {
        val data = decrypt(input, pass)
        var added = 0
        var skipped = 0
        try {
            db.withTransaction {
                var current: String? = null
                val reader = data.inputStream().bufferedReader()
                while (true) {
                    val line = reader.readLine() ?: break
                    val value = JSONObject(line)
                    val id = value.getString("id")
                    require(id.isNotBlank() && id.length <= 256)
                    val created = value.getLong("created")
                    when (value.getString("kind")) {
                        "chat" -> {
                            current = null
                            if (db.conversationDao().getById(id) != null) { skipped++; continue }
                            db.conversationDao().insert(ConversationEntity(id, value.getString("title").take(200),
                                created, value.getLong("updated"), value.optBoolean("pinned"), server = server))
                            current = id
                            added++
                        }
                        "message" -> {
                            val cid = current ?: continue
                            require(db.messageDao().getById(id) == null)
                            val role = value.getString("role").takeIf { it == "user" || it == "assistant" } ?: "system"
                            val text = value.getString("text")
                            require(text.toByteArray().size < 1_950_000)
                            db.messageDao().insert(MessageEntity(id, cid, role, text, created,
                                failure = value.optString("failure").take(256)))
                        }
                        else -> error("Unknown record")
                    }
                }
                require(added + skipped > 0)
            }
        } catch (_: Exception) { throw Problem("无法恢复此备份，已保留原有对话") }
        finally { data.fill(0) }
        return added to skipped
    }
}
