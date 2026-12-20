package com.hermes.chat.data.preferences

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hermes.chat.data.model.Attachment
import com.hermes.chat.data.remote.*
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Draft(val text: String = "", val files: List<Attachment> = emptyList()) {
    val empty get() = text.isBlank() && files.isEmpty()
    override fun toString() = "Draft(files=${files.size})"
}

data class Appearance(
    val mode: String = "system",
    val font: Int = 16,
    val keepAwake: Boolean = false,
    val privateScreen: Boolean = true,
    val notifications: Boolean = false
)

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("hermes_native", Context.MODE_PRIVATE)
    private val alias = "hermes.connection.v1"
    private val vault get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey {
        (vault.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(s: String): String = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key())
        val encrypted = doFinal(s.toByteArray())
        Base64.encodeToString(iv + encrypted, Base64.NO_WRAP)
    }

    private fun open(value: String): String = Cipher.getInstance("AES/GCM/NoPadding").run {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    @Synchronized
    fun connection(): Connection {
        val raw = prefs.getString("sealed", null) ?: return Connection()
        val o = JSONObject(open(raw))
        return Connection(o.str("lan"), o.str("tunnel"), o.str("key"),
            Route.valueOf(o.str("route")), o.str("model"), o.str("prompt"),
            o.str("cfId"), o.str("cfSecret"), Protocol.valueOf(o.str("protocol")), o.optBoolean("allowLanHttp"))
    }

    val server get() = prefs.getString("server", null) ?: "primary"

    @Synchronized
    fun save(c: Connection, newServer: Boolean = false) {
        val json = JSONObject().apply {
            put("lan", c.lan); put("tunnel", c.tunnel); put("key", c.apiKey)
            put("cfId", c.cfId); put("cfSecret", c.cfSecret)
            put("route", c.route.name); put("protocol", c.protocol.name)
            put("model", c.model); put("prompt", c.prompt); put("allowLanHttp", c.allowLanHttp)
        }
        val value = seal(json.toString())
        check(open(value) == json.toString())
        check(prefs.edit().putString("sealed", value)
            .putString("server", if (newServer) UUID.randomUUID().toString() else server).commit())
    }

    var current: String
        get() = prefs.getString("current", "").orEmpty()
        set(value) { prefs.edit().putString("current", value).apply() }
    var appearance: Appearance
        get() = Appearance(prefs.getString("mode", "system").orEmpty(), prefs.getInt("font", 16),
            prefs.getBoolean("keep", false), prefs.getBoolean("private", true), prefs.getBoolean("notify", false))
        set(a) {
            prefs.edit().putString("mode", a.mode).putInt("font", a.font).putBoolean("keep", a.keepAwake)
                .putBoolean("private", a.privateScreen).putBoolean("notify", a.notifications).apply()
        }

    fun draft(id: String) = Draft(prefs.getString("text:$id", "").orEmpty(),
        Attachment.listFromJson(prefs.getString("files:$id", "").orEmpty()))

    fun setDraft(id: String, draft: Draft) {
        prefs.edit().apply {
            if (draft.text.isEmpty()) remove("text:$id") else putString("text:$id", draft.text)
            if (draft.files.isEmpty()) remove("files:$id") else putString("files:$id", Attachment.listToJson(draft.files))
        }.apply()
    }

    /** Only a count is kept for the on-device migration receipt. */
    var migration: String
        get() = prefs.getString("migrated", "").orEmpty()
        set(value) { check(prefs.edit().putString("migrated", value).commit()) }
}
