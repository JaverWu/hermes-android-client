package com.hermes.chat.data.model

import org.json.JSONArray
import org.json.JSONObject

/** Only structured server prompts can become actions. There is no command detection in markdown. */
data class ApprovalRequest(
    val id: String,
    val title: String,
    val detail: String,
    val options: List<String>,
    val run: String = "",
    val kind: String = "approval"
) {
    fun json() = JSONObject().put("id", id).put("title", title).put("detail", detail)
        .put("options", JSONArray(options)).put("run", run).put("kind", kind).toString()

    companion object {
        fun stored(value: String): ApprovalRequest? {
            if (value.isBlank()) return null
            return runCatching {
                val o = JSONObject(value)
                val opts = o.getJSONArray("options")
                ApprovalRequest(o.getString("id"), o.getString("title"), o.getString("detail"),
                    List(opts.length()) { opts.getString(it) }, o.getString("run"), o.getString("kind"))
            }.getOrNull()
        }
    }
}
