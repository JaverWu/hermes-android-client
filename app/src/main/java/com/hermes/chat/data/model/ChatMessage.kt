package com.hermes.chat.data.model

import com.hermes.chat.data.remote.Problem

/** 发送给 Hermes 后端的单条消息。带附件时，[content] 会以多模态 content 数组发送。 */
data class ChatMessage(
    val role: String,
    val content: String,
    val attachments: List<Attachment> = emptyList()
) {
    /** Hermes rejects generic file parts. Include UTF-8 documents only on the turn that selected them. */
    fun prepare(): ChatMessage {
        if (attachments.isEmpty()) return this
        val (images, documents) = attachments.partition { it.mime.startsWith("image/") }
        val text = buildString {
            append(content)
            documents.forEach {
                if (isNotEmpty()) append("\n\n")
                append("【文本附件 · ").append(it.name.take(160)).append("】\n").append(it.readText())
                if (length > 64000) throw Problem("正文和文本附件合计过长，请缩短后发送")
            }
        }
        return copy(content = text, attachments = images)
    }
}
