package io.github.mangi.eta.ui.markdown.rich

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import io.github.mangi.eta.ui.components.LocalChatMessageIdentity
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 写作文档卡：预览 + 复制全文 + 编辑 + 导出 Markdown。
 *
 * 编辑内容持久化到 app private 目录（按 会话+消息+块+原文指纹 隔离），
 * 卡片显示「已修改」并允许一键恢复原文（删除草稿文件）；导出与复制始终使用当前修订。
 * 无消息身份（无会话、非聊天预览）时退回会话内状态，明确仅临时，不假扮会话作用域。
 *
 * 交互约束：
 * - 草稿读回（restored=false）期间禁用编辑/复制/导出/恢复原文，防止读回前用原文覆盖草稿；
 * - 保存与恢复原文都是先 IO 成功、再更新 UI；失败显示错误并保留编辑/草稿，绝不吞错；
 * - busy 期间按钮禁用，防双击重复提交；错误同时显示在编辑对话框内（modal 会盖住卡片错误行）。
 */
@Composable
internal fun MarkdownDocumentCard(
    spec: DocumentBlockSpec,
    style: MarkdownStyle,
    blockOffset: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val identity = LocalChatMessageIdentity.current

    // 有持久化身份时才生成稳定键；无身份（含无会话）一律临时模式。
    // legacyKey 是键转义加固前的历史键，旧版草稿文件以它命名；恢复/清理时回退读，保证旧稿兼容。
    val stableKey = remember(spec, identity, blockOffset) {
        DocumentDraftKeys.stableKey(
            conversationId = identity?.conversationId,
            messageId = identity?.messageId,
            blockId = spec.id,
            blockOffset = blockOffset,
            originalFingerprint = DocumentDraftKeys.fingerprint(spec.content),
        )
    }
    val legacyKey = remember(spec, identity, blockOffset) {
        DocumentDraftKeys.legacyKey(
            conversationId = identity?.conversationId,
            messageId = identity?.messageId,
            blockId = spec.id,
            blockOffset = blockOffset,
            originalFingerprint = DocumentDraftKeys.fingerprint(spec.content),
        )
    }
    val draftStore = remember(stableKey) { stableKey?.let { DocumentDraftStore(documentDraftDir(context)) } }
    val scope = rememberCoroutineScope()

    // key() 作为位置输入：键变化时重新初始化；rememberSaveable 让未保存编辑撑过 UI 销毁
    //（进程内恢复；不声称跨冷启动自动保存未提交内容）。
    val positionalKey = stableKey ?: "doc-transient-$blockOffset"
    var content by rememberSaveable(positionalKey) { mutableStateOf(spec.content) }
    var editing by rememberSaveable(positionalKey, spec) { mutableStateOf(false) }
    var copied by remember(positionalKey) { mutableStateOf(false) }
    var cardError by remember(positionalKey) { mutableStateOf<String?>(null) }
    var dialogError by remember(positionalKey) { mutableStateOf<String?>(null) }
    var saving by remember(positionalKey) { mutableStateOf(false) }
    var clearing by remember(positionalKey) { mutableStateOf(false) }

    // restored=false 表示持久化草稿尚未读回：期间禁用所有相关动作，避免读回前被原文覆盖。
    var restored by remember(positionalKey) { mutableStateOf(stableKey == null) }

    LaunchedEffect(positionalKey, spec.content) {
        if (restored) return@LaunchedEffect
        val store = draftStore
        val key = stableKey
        if (store == null || key == null) {
            restored = true
            return@LaunchedEffect
        }
        val record = withContext(Dispatchers.IO) {
            runCatching { store.load(key, legacyKey, spec.content) }.getOrNull()
        }
        if (record != null && !editing) content = record.revisedContent
        restored = true
    }

    val busy = saving || clearing || !restored
    val edited = content != spec.content
    val cardShape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(style.codeBackground, cardShape)
            .border(0.5.dp, style.subtleBorderColor, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = spec.title,
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                color = style.strongColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                Spacer(Modifier.width(8.dp))
                Pill(text = "处理中…", style = style, accent = style.secondaryColor)
            } else if (edited) {
                Spacer(Modifier.width(8.dp))
                Pill(text = "已修改", style = style, accent = MiuixTheme.colorScheme.primary)
            }
            Spacer(Modifier.width(8.dp))
            Pill(text = kindLabel(spec.kind), style = style, accent = style.secondaryColor)
        }

        // 预览：最多 6 行，超出省略
        Text(
            text = content,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontFamily = if (spec.kind == DocumentKind.CodeDoc) FontFamily.Monospace else null,
            ),
            color = style.textColor,
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
        )

        cardError?.let { message ->
            Text(
                text = message,
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = MiuixTheme.colorScheme.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionChip(
                text = if (copied) "已复制" else "复制全文",
                style = style,
                enabled = !busy,
                onClick = {
                    if (copyToClipboard(context, content)) {
                        copied = true
                    } else {
                        cardError = "复制失败，请重试"
                    }
                },
            )
            ActionChip(text = "编辑", style = style, enabled = !busy, onClick = {
                dialogError = null
                editing = true
            })
            ActionChip(
                text = "导出 Markdown",
                style = style,
                enabled = !busy,
                onClick = {
                    if (!exportMarkdown(context, spec.title, content)) {
                        cardError = "导出失败，请重试"
                    }
                },
            )
            if (edited) {
                ActionChip(
                    text = if (clearing) "恢复中…" else "恢复原文",
                    style = style,
                    enabled = !busy,
                    onClick = {
                        cardError = null
                        val store = draftStore
                        val key = stableKey
                        if (store == null || key == null) {
                            // 临时模式：无草稿文件，直接还原。
                            content = spec.content
                            return@ActionChip
                        }
                        clearing = true
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching { store.clear(key, legacyKey) }
                            }
                            clearing = false
                            result.fold(
                                onSuccess = {
                                    // IO 成功后才更新 UI；失败时保留草稿与错误提示。
                                    content = spec.content
                                },
                                onFailure = { cardError = "恢复原文失败，草稿已保留，请重试" },
                            )
                        }
                    },
                )
            }
        }
    }

    if (editing) {
        DocumentEditorDialog(
            title = spec.title,
            initial = content,
            style = style,
            error = dialogError,
            saving = saving,
            onDismiss = {
                if (!saving) {
                    editing = false
                    dialogError = null
                }
            },
            onSave = { updated ->
                if (saving) return@DocumentEditorDialog
                dialogError = null
                if (updated == spec.content) {
                    // 与原文一致：等价于恢复原文，同样先清草稿成功再关对话框。
                    val store = draftStore
                    val key = stableKey
                    if (store == null || key == null) {
                        content = updated
                        editing = false
                        return@DocumentEditorDialog
                    }
                    saving = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { store.clear(key, legacyKey) }
                        }
                        saving = false
                        result.fold(
                            onSuccess = {
                                content = updated
                                editing = false
                            },
                            onFailure = {
                                dialogError = "草稿清理失败，编辑内容仍在，请重试"
                                cardError = "恢复原文失败，草稿已保留，请重试"
                            },
                        )
                    }
                    return@DocumentEditorDialog
                }
                val store = draftStore
                val key = stableKey
                if (store == null || key == null) {
                    // 无持久化身份：仅内存临时编辑。
                    content = updated
                    editing = false
                    return@DocumentEditorDialog
                }
                saving = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { store.save(key, spec.content, updated) }
                    }
                    saving = false
                    result.fold(
                        onSuccess = {
                            content = updated
                            editing = false
                        },
                        onFailure = {
                            // 旧草稿在 store 内原子保留；编辑框不关，提示用户重试。
                            dialogError = "草稿保存失败，编辑内容仍在，请重试"
                        },
                    )
                }
            },
        )
    }
}

/** 草稿目录：只拼路径不 mkdirs；目录创建由 DocumentDraftStore.save 在 IO 线程负责。 */
internal fun documentDraftDir(context: Context): File =
    File(context.applicationContext.filesDir, "document_drafts")

@Composable
private fun Pill(text: String, style: MarkdownStyle, accent: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
            color = accent,
            maxLines = 1,
        )
    }
}

@Composable
private fun ActionChip(text: String, style: MarkdownStyle, enabled: Boolean = true, onClick: () -> Unit) {
    val contentColor = if (enabled) style.textColor else style.textColor.copy(alpha = 0.38f)
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .border(0.5.dp, style.subtleBorderColor.copy(alpha = if (enabled) 1f else 0.5f), CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun DocumentEditorDialog(
    title: String,
    initial: String,
    style: MarkdownStyle,
    error: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    // 未保存的编辑框内容：rememberSaveable 撑过 UI 销毁；key 绑定文档身份，切稿不串内容。
    var draft by rememberSaveable(positionalEditorKey(title, initial)) { mutableStateOf(initial) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = !saving),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(style.codeBackground)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                    color = style.strongColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                ActionChip(text = "取消", style = style, enabled = !saving, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                ActionChip(
                    text = if (saving) "保存中…" else "保存",
                    style = style,
                    enabled = !saving,
                    onClick = { onSave(draft) },
                )
            }
            error?.let { message ->
                Text(
                    text = message,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                    color = MiuixTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(style.quoteBackground)
                    .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(12.dp))
                    .padding(12.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    readOnly = saving,
                    textStyle = MiuixTheme.textStyles.footnote1.copy(
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = style.textColor,
                    ),
                    cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                )
            }
        }
    }
}

/** 编辑框草稿的位置键：标题 + 初始内容即可区分不同文档，避免跨稿串内容。 */
private fun positionalEditorKey(title: String, initial: String): String = "doc-editor|$title|${initial.hashCode()}"

private fun kindLabel(kind: DocumentKind): String = when (kind) {
    DocumentKind.Article -> "文章"
    DocumentKind.Email -> "邮件"
    DocumentKind.Outline -> "大纲"
    DocumentKind.Notes -> "笔记"
    DocumentKind.CodeDoc -> "技术文档"
    DocumentKind.Generic -> "文档"
}

private fun copyToClipboard(context: Context, text: String): Boolean =
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return@runCatching false
        manager.setPrimaryClip(ClipData.newPlainText("document", text))
        true
    }.getOrDefault(false)

/** 写到 cache 再用 FileProvider 分享，用户可存到任意位置，不依赖存储权限。失败返回 false 供 UI 提示。 */
private fun exportMarkdown(context: Context, title: String, content: String): Boolean =
    runCatching {
        val safeName = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(40).ifBlank { "document" }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "$safeName.md")
        file.writeText(content)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "导出 Markdown").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
