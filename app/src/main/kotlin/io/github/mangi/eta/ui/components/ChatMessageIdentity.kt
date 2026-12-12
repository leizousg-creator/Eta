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
