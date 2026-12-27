package com.kitty.agent.ui.chat

import com.kitty.agent.agent.TodoItem
import com.kitty.agent.agent.AgentEvent
import com.kitty.agent.agent.SubagentRunInfo
import com.kitty.agent.agent.llm.Usage
import com.kitty.agent.agent.mcp.McpServerState
import com.kitty.agent.agent.tool.ApprovalRequest
import com.kitty.agent.agent.workspace.Workspace
import com.kitty.agent.data.AppSettings
import com.kitty.agent.data.Session
import com.kitty.agent.data.SessionSearchHit
import com.kitty.agent.data.context.ContextSnapshot

enum class ToolStatus { WAITING, RUNNING, DONE, ERROR }

/**
 * 用户消息气泡上的插话状态徽标。
 * 运行中发送默认进入输入框上方的排队条（[ChatUiState.steerQueue]），
 * 由三点菜单决定「立即插话 / 编辑 / 删除」；只有立即插话才产生气泡徽标。
 */
enum class SteeringState { NONE, PENDING_INJECT, INJECTED }

data class UiToolCall(
    val id: String,
    val name: String,
    val arguments: String,
    val output: String = "",
    val status: ToolStatus = ToolStatus.WAITING,
    val summary: String? = null,
    val subagentRun: SubagentRunInfo? = null,
)

sealed interface ChatItem {
    val key: String

    data class User(
        override val key: String,
        val text: String,
        val attachments: List<String> = emptyList(),
        val imageCount: Int = 0,
        val createdAt: Long = System.currentTimeMillis(),
        /** 运行中发送的插话状态；普通用户消息恒为 NONE。 */
        val steeringState: SteeringState = SteeringState.NONE,
    ) : ChatItem

    data class Assistant(
        override val key: String,
        val text: String = "",
        val reasoning: String = "",
        val toolCalls: List<UiToolCall> = emptyList(),
        val streaming: Boolean = true,
        val interrupted: Boolean = false,
        val createdAt: Long = System.currentTimeMillis(),
        val usage: Usage? = null,
        val elapsedMs: Long = 0L,
        val firstTokenMs: Long = 0L,
    ) : ChatItem

    data class Note(
        override val key: String,
        val text: String,
        val error: Boolean = false,
    ) : ChatItem
}

/** 有后台任务运行时尝试开启新任务，等待用户确认继续原任务还是暂停并开新任务。 */
data class PendingTaskSwitch(
    val runningTitle: String,
    val runningSessionId: String,
)

data class ChatUiState(
    val ready: Boolean = false,
    val sessions: List<Session> = emptyList(),
    val searchHits: List<SessionSearchHit> = emptyList(),
    val session: Session? = null,
    val workspaces: List<Workspace> = emptyList(),
    val workspace: Workspace? = null,
    val items: List<ChatItem> = emptyList(),
    val isRunning: Boolean = false,
    /** 当前正在运行（前台或后台）的会话 id；抽屉任务列表据此只标识运行中的会话。 */
    val runningSessionId: String? = null,
    /** 另一个会话正在后台运行时的标题与 id，用于在聊天页提示用户可切回查看。 */
    val backgroundRunningTitle: String? = null,
    val backgroundRunningSessionId: String? = null,
    /** 新任务与后台任务的切换确认（非空时展示确认弹窗）。 */
    val pendingTaskSwitch: PendingTaskSwitch? = null,
    /** 运行中发送的排队条（FIFO）：run 结束后逐条自动发送；每条可插话/编辑/删除。 */
    val steerQueue: List<String> = emptyList(),
    val error: String? = null,
    /** 密钥/提供商密文无法解密时的常驻提示，设置页与聊天页都会展示。 */
    val secretWarning: String? = null,
    val todo: List<TodoItem> = emptyList(),
    val pendingApproval: ApprovalRequest? = null,
    /** ask_user 工具发起的用户提问（非空时展示提问弹窗：推荐项 + 自定义输入）。 */
    val pendingAskUser: com.kitty.agent.agent.tool.AskUserRequest? = null,
    val usage: Usage? = null,
    val settings: AppSettings = AppSettings(),
    val mcpStates: List<McpServerState> = emptyList(),
    val contextStats: AgentEvent.ContextStats? = null,
    /** 当前会话逐轮上下文快照（从磁盘加载），供「上下文」透视页展示。 */
    val contextSnapshots: List<ContextSnapshot> = emptyList(),
)

data class AttachmentInput(
    val name: String,
    val mimeType: String,
    val bytes: ByteArray,
    val isImage: Boolean,
)
