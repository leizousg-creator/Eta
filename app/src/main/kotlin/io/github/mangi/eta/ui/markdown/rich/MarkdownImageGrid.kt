package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 图片网格：单图按原始比例自适应（高度封顶 300dp），2~4 张走 2×2 等分网格并带序号角标，
 * 点击任意一张打开全屏查看。加载失败显示破图占位，不影响整条消息。
 */
@Composable
internal fun MarkdownImageGrid(
    spec: ImageGridSpec,
    style: MarkdownStyle,
    modifier: Modifier = Modifier,
) {
    val items = remember(spec.items) { spec.items.take(4) }
    if (items.isEmpty()) return
    var previewIndex by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!spec.title.isNullOrBlank()) {
            Text(
                text = spec.title,
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = style.strongColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (items.size == 1) {
            val item = items.first()
            GridImageTile(
                item = item,
                style = style,
                modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                single = true,
                onClick = { previewIndex = 0 },
            )
            if (!item.caption.isNullOrBlank()) {
                Text(
                    text = item.caption,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp),
                    color = style.secondaryColor,
                )
            }
        } else {
            val rows = remember(items) { items.chunked(2) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEachIndexed { rowIdx, rowItems ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowItems.forEachIndexed { colIdx, item ->
                            val globalIdx = rowIdx * 2 + colIdx
                            key(item.url, globalIdx) {
                                Box(modifier = Modifier.weight(1f)) {
                                    GridImageTile(
                                        item = item,
                                        style = style,
                                        modifier = Modifier.fillMaxWidth().aspectRatio(1f),
                                        single = false,
                                        badge = globalIdx + 1,
                                        onClick = { previewIndex = globalIdx },
                                    )
                                }
                            }
                        }
                        if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    val index = previewIndex
    if (index != null) {
        ImagePreviewDialog(
            items = items,
            initialIndex = index,
            onDismiss = { previewIndex = null },
        )
    }
}

@Composable
private fun GridImageTile(
    item: ImageGridItemSpec,
    style: MarkdownStyle,
    modifier: Modifier,
    single: Boolean,
    badge: Int? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    var bitmap by remember(item.url) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(item.url) { mutableStateOf(false) }
    LaunchedEffect(item.url) {
        bitmap = MarkdownImageLoader.load(context, item.url)
        failed = bitmap == null
    }
    val shape = RoundedCornerShape(if (single) 14.dp else 10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(style.quoteBackground)
            .clickable(enabled = bitmap != null, onClick = onClick),
    ) {
        val image = bitmap
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = item.caption,
                modifier = Modifier.fillMaxSize().clip(shape),
                contentScale = if (single) ContentScale.Fit else ContentScale.Crop,
            )
        } else if (failed) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Image),
                contentDescription = null,
                modifier = Modifier.align(Alignment.Center).size(24.dp),
                tint = style.secondaryColor,
            )
        } else {
            Text(
                text = "加载中",
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = style.secondaryColor,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        if (badge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .clip(CircleShape)
                    .background(style.codeBackground.copy(alpha = 0.75f))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text(
                    text = badge.toString(),
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                    color = style.secondaryColor,
                )
            }
        }
    }
}

@Composable
private fun ImagePreviewDialog(
    items: List<ImageGridItemSpec>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var index by remember { mutableStateOf(initialIndex.coerceIn(0, items.lastIndex)) }
    var bitmap by remember(index) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(index) {
        bitmap = MarkdownImageLoader.load(context, items[index].url, maxDimensionPx = 2200)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = items[index].caption,
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                    contentScale = ContentScale.Fit,
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .clip(CircleShape)
                    .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f))
                    .clickable(onClick = onDismiss)
                    .padding(8.dp),
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                    contentDescription = "关闭",
                    modifier = Modifier.size(20.dp),
                    tint = androidx.compose.ui.graphics.Color.White,
                )
            }
            if (items.size > 1) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(20.dp)
                        .clip(CircleShape)
                        .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = "上一张",
                        style = MiuixTheme.textStyles.footnote2,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.clickable {
                            index = (index - 1 + items.size) % items.size
                        },
                    )
                    Text(
                        text = "${index + 1} / ${items.size}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f),
                    )
                    Text(
                        text = "下一张",
                        style = MiuixTheme.textStyles.footnote2,
                        color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.clickable {
                            index = (index + 1) % items.size
                        },
                    )
                }
            }
        }
    }
}
