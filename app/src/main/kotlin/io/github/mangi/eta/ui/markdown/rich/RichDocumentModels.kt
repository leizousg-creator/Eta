package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.runtime.Immutable
import org.json.JSONObject

/**
 * 写作文档卡的数据契约。
 *
 * 模型在 ```doc / eta-doc 代码块里输出 JSON：
 *
 * ```json
 * {"title":"周报草稿","kind":"article","content":"# 本周进展\n…"}
 * ```
 *
 * 也接受 ```doc 后直接跟正文（没有 JSON 时整段当正文，标题取首行）。
 */
@Immutable
internal enum class DocumentKind { Article, Email, Outline, Notes, CodeDoc, Generic }

@Immutable
internal data class DocumentBlockSpec(
    val id: String?,
    val title: String,
    val kind: DocumentKind,
    val content: String,
)

internal object RichDocumentParser {

    fun parse(raw: String): DocumentBlockSpec? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        // 先按 JSON 试；不是 JSON 就把整段当正文
        runCatching {
            val root = JSONObject(text)
            val content = root.optString("content").ifEmpty { root.optString("body") }
            if (content.isNotBlank()) {
                return DocumentBlockSpec(
                    id = root.optString("id").trim().takeIf { it.isNotEmpty() },
                    title = root.optString("title").trim().ifEmpty { firstLineTitle(content) },
                    kind = parseKind(root.optString("kind")),
                    content = content,
                )
            }
        }
        return DocumentBlockSpec(
            id = null,
            title = firstLineTitle(text),
            kind = DocumentKind.Generic,
            content = text,
        )
    }

    private fun firstLineTitle(content: String): String =
        content.lineSequence().firstOrNull { it.isNotBlank() }
            ?.trim()?.removePrefix("#")?.trim()?.take(40)
            ?.takeIf { it.isNotEmpty() } ?: "文档"

    private fun parseKind(raw: String): DocumentKind = when (raw.trim().lowercase()) {
        "article", "post", "blog" -> DocumentKind.Article
        "email", "mail" -> DocumentKind.Email
        "outline", "plan" -> DocumentKind.Outline
        "notes", "note" -> DocumentKind.Notes
        "codedoc", "code", "doc" -> DocumentKind.CodeDoc
        else -> DocumentKind.Generic
    }
}
