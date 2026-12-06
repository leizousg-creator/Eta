package io.github.mangi.eta.ui.markdown

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.markdown.rich.EtaTaskStatusCard
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 任务状态卡块：JSON 解析成功就画进度卡，失败退回原文，不白屏。
 */
@Composable
internal fun MarkdownTaskStatusBlock(block: MarkdownTaskStatus, scope: MarkdownRenderScope) {
    val spec = block.spec
    if (spec != null) {
        EtaTaskStatusCard(spec = spec, style = scope.style)
        return
    }
    val style = scope.style
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(style.codeBackground)
            .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(12.dp))
            .padding(12.dp),
    ) {
        Text(
            text = "任务卡数据解析失败，下面是原始内容",
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            color = style.secondaryColor,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = block.rawSource,
            style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
            color = style.secondaryColor,
        )
    }
}
