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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import java.io.File
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 写作文档卡：预览 + 复制全文 + 编辑 + 导出 Markdown。
 *
 * 编辑内容保存在会话内的 Compose 状态里（不落库），卡片会显示「已修改」并允许一键恢复原文；
 * 导出走 FileProvider 分享，用户可以存到任意位置，不依赖存储权限。
 */
@Composable
internal fun MarkdownDocumentCard(
    spec: DocumentBlockSpec,
    style: MarkdownStyle,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var content by remember(spec) { mutableStateOf(spec.content) }
    var editing by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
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
            if (edited) {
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

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionChip(
                text = if (copied) "已复制" else "复制全文",
                style = style,
                onClick = {
                    copyToClipboard(context, content)
                    copied = true
                },
            )
            ActionChip(text = "编辑", style = style, onClick = { editing = true })
            ActionChip(text = "导出 Markdown", style = style, onClick = { exportMarkdown(context, spec.title, content) })
            if (edited) {
                ActionChip(text = "恢复原文", style = style, onClick = { content = spec.content })
            }
        }
    }

    if (editing) {
        DocumentEditorDialog(
            title = spec.title,
            initial = content,
            style = style,
            onDismiss = { editing = false },
            onSave = { updated ->
                content = updated
                editing = false
            },
        )
    }
}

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
private fun ActionChip(text: String, style: MarkdownStyle, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .border(0.5.dp, style.subtleBorderColor, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
            color = style.textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun DocumentEditorDialog(
    title: String,
    initial: String,
    style: MarkdownStyle,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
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
                ActionChip(text = "取消", style = style, onClick = onDismiss)
                Spacer(Modifier.width(8.dp))
                ActionChip(text = "保存", style = style, onClick = { onSave(draft) })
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

private fun kindLabel(kind: DocumentKind): String = when (kind) {
    DocumentKind.Article -> "文章"
    DocumentKind.Email -> "邮件"
    DocumentKind.Outline -> "大纲"
    DocumentKind.Notes -> "笔记"
    DocumentKind.CodeDoc -> "技术文档"
    DocumentKind.Generic -> "文档"
}

private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        manager?.setPrimaryClip(ClipData.newPlainText("document", text))
    }
}

/** 写到 cache 再用 FileProvider 分享，用户可存到任意位置，不依赖存储权限。 */
private fun exportMarkdown(context: Context, title: String, content: String) {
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
    }
}
