package io.github.mangi.eta.ui.markdown

import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Mermaid 流程图块：离线引擎（assets/mermaid/mermaid.min.js）在 WebView 里渲染，
 * 不走网络。点击「全屏」可以在独立弹窗里双指缩放查看。
 *
 * 渲染失败时 HTML 会显示错误信息，正文仍保留原始代码可复制。
 */
@Composable
internal fun MarkdownDiagramBlock(block: MarkdownDiagram, scope: MarkdownRenderScope) {
    val style = scope.style
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(style.codeBackground)
            .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(12.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 34.dp)
                .background(style.codeHeaderBackground)
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Mermaid 图",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = style.secondaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(text = "全屏", onClick = { expanded = true })
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.5.dp)
                .background(style.subtleBorderColor),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .padding(horizontal = 6.dp, vertical = 6.dp),
        ) {
            MermaidWebView(source = block.source, modifier = Modifier.fillMaxSize())
        }
    }

    if (expanded) {
        Dialog(
            onDismissRequest = { expanded = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(style.codeBackground)
                    .padding(12.dp),
            ) {
                MermaidWebView(source = block.source, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun MermaidWebView(source: String, modifier: Modifier) {
    val dark = isSystemInDarkTheme()
    val payload = remember(source, dark) {
        "renderMermaid(" + JSONObject.quote(source) + ", " + dark + ")"
    }
    var pageReady by remember { mutableStateOf(false) }
    var rendered by remember { mutableStateOf<String?>(null) }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = true
                settings.domStorageEnabled = true
                settings.setSupportZoom(true)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        pageReady = true
                    }
                }
                loadUrl("file:///android_asset/mermaid/mermaid_preview.html")
            }
        },
        update = { webView ->
            // 页面加载完成前调用会丢，等 onPageFinished 之后；
            // 同一个 payload 只渲染一次，避免重组时反复重绘。
            if (pageReady && rendered != payload) {
                rendered = payload
                webView.evaluateJavascript(payload, null)
            }
        },
        onRelease = { webView ->
            runCatching {
                webView.stopLoading()
                webView.destroy()
            }
        },
    )
}
