package io.github.mangi.eta.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 当前渲染中的消息身份，用于聊天内交互块（文档卡草稿等）生成持久化稳定键。
 *
 * conversationId 来自聊天舞台（conversationKey），messageId 由每条消息覆盖填充；
 * 无会话（conversationKey 为 null）或非聊天预览不提供该 Local，保持 null，
 * 相关功能据此退回仅内存的临时模式，不假扮会话作用域。
 */
internal data class ChatMessageIdentity(
    val conversationId: String?,
    val messageId: String,
)

internal val LocalChatMessageIdentity = staticCompositionLocalOf<ChatMessageIdentity?> { null }

/**
 * 表单提交的会话级锁：流式生成、压缩、分支或消息编辑期间为 true，
 * 表单卡据此禁用提交，防止 spec 增量把答案重置或提交进正在被修改的消息。
 * 由聊天会话组合提供；非聊天场景缺省 false（锁与提交由宿主缺失兜底）。
 */
internal val LocalChatFormSubmissionLock = androidx.compose.runtime.compositionLocalOf { false }
