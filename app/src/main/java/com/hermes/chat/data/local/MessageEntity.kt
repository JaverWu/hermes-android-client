package com.hermes.chat.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.hermes.chat.data.model.Attachment
import com.hermes.chat.data.model.ToolCall
import com.hermes.chat.data.model.toolCallsFromJson

@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    /** 取值见 [ROLE_USER] / [ROLE_ASSISTANT] / [ROLE_APPROVAL] / [ROLE_SYSTEM] */
    val role: String,
    val content: String,
    val createdAt: Long,
    /** [TYPE_NORMAL]、[TYPE_APPROVAL] 或等待网络恢复的 [TYPE_PAUSED_RUN]。 */
    val type: String = TYPE_NORMAL,
    /** 审批选项，使用 \n 连接存储 */
    val optionsJson: String = "",
    val approvalTitle: String = "",
    val approvalDetail: String = "",
    /** [STATUS_PENDING] 或 [STATUS_RESOLVED]，仅审批消息有意义 */
    val approvalStatus: String = STATUS_PENDING,
    /** 推理（思考）过程全文：流式结束后持久化，供折叠/展开展示 */
    @ColumnInfo(defaultValue = "")
    val reasoning: String = "",
    /** 工具调用进度卡片 JSON（见 [ToolCall]），持久化供展示 */
    @ColumnInfo(defaultValue = "")
    val toolCallsJson: String = "",
    /** 是否仍在流式输出中（由前台 Service 持有）。用于页面切换/重进时区分"进行中"与"空气泡"。 */
    @ColumnInfo(defaultValue = "0")
    val isStreaming: Boolean = false,
    /** 附件列表 JSON（见 [Attachment]）。仅 user 消息有意义，空串表示无附件。 */
    @ColumnInfo(defaultValue = "")
    val attachmentsJson: String = "",
    @ColumnInfo(defaultValue = "") val runId: String = "",
    @ColumnInfo(defaultValue = "-1") val wireSeq: Long = -1,
    @ColumnInfo(defaultValue = "") val failure: String = "",
    @ColumnInfo(defaultValue = "") val requestJson: String = "",
    @ColumnInfo(defaultValue = "") val route: String = "",
    @ColumnInfo(defaultValue = "0") val resumable: Boolean = false
) {
    fun options(): List<String> =
        if (optionsJson.isBlank()) emptyList()
        else optionsJson.split("\n").filter { it.isNotBlank() }

    fun toolCalls(): List<ToolCall> = toolCallsFromJson(toolCallsJson)

    /** 反序列化附件列表（空串返回空列表）。 */
    fun attachments(): List<Attachment> = Attachment.listFromJson(attachmentsJson)

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val ROLE_APPROVAL = "approval"
        const val ROLE_SYSTEM = "system"

        const val TYPE_NORMAL = "normal"
        // A parked assistant run is distinct from an explicit stop or a terminal server error.
        const val TYPE_PAUSED_RUN = "paused_run"
        const val TYPE_APPROVAL = "approval"

        const val STATUS_PENDING = "pending"
        const val STATUS_RESOLVED = "resolved"
    }
}
