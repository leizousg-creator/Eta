package io.github.mangi.eta.ui.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/**
 * 代码块语法高亮：手写状态机分词，不引第三方库。
 *
 * 只覆盖常见语言（kotlin/java/js/ts/python/shell/json/xml/sql/gradle），
 * 认不出来就原样返回 —— 高亮失败绝不能影响代码本身的可读性与复制。
 *
 * 分词只做一次（调用方用 remember 缓存），长代码也不会在重组时反复扫描。
 */
internal object CodeHighlighter {

    private enum class Kind { KEYWORD, STRING, COMMENT, NUMBER, FUNCTION }

    private data class LangSpec(
        val keywords: Set<String>,
        val lineComments: List<String>,
        val blockComment: Pair<String, String>? = null,
        val tripleQuote: Boolean = false,
        val singleQuoteString: Boolean = true,
        val backtickString: Boolean = false,
    )

    private val KOTLIN_KEYWORDS = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var", "if", "else",
        "when", "for", "while", "do", "return", "break", "continue", "try", "catch", "finally",
        "throw", "is", "as", "in", "out", "null", "true", "false", "this", "super", "override",
        "private", "public", "protected", "internal", "open", "abstract", "sealed", "data",
        "enum", "companion", "init", "constructor", "suspend", "inline", "lateinit", "by",
        "where", "typealias", "const", "annotation", "crossinline", "reified", "operator",
    )
    private val JAVA_KEYWORDS = setOf(
        "package", "import", "class", "interface", "enum", "extends", "implements", "public",
        "private", "protected", "static", "final", "void", "int", "long", "double", "float",
        "boolean", "char", "byte", "short", "new", "return", "if", "else", "for", "while",
        "do", "switch", "case", "break", "continue", "try", "catch", "finally", "throw",
        "throws", "this", "super", "null", "true", "false", "instanceof", "synchronized",
        "volatile", "transient", "abstract", "native", "record", "var",
    )
    private val JS_KEYWORDS = setOf(
        "const", "let", "var", "function", "return", "if", "else", "for", "while", "do",
        "switch", "case", "break", "continue", "new", "class", "extends", "super", "this",
        "import", "export", "from", "default", "async", "await", "try", "catch", "finally",
        "throw", "typeof", "instanceof", "null", "undefined", "true", "false", "interface",
        "type", "enum", "implements", "readonly", "public", "private", "protected", "static",
    )
    private val PYTHON_KEYWORDS = setOf(
        "def", "class", "import", "from", "as", "return", "if", "elif", "else", "for", "while",
        "break", "continue", "try", "except", "finally", "raise", "with", "lambda", "yield",
        "global", "nonlocal", "assert", "del", "pass", "None", "True", "False", "and", "or",
        "not", "in", "is", "async", "await", "self",
    )
    private val SHELL_KEYWORDS = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done", "case", "esac",
        "function", "return", "exit", "export", "local", "readonly", "shift", "source",
        "echo", "cd", "sudo", "su", "set", "unset", "trap", "eval", "exec",
    )
    private val SQL_KEYWORDS = setOf(
        "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
        "create", "table", "drop", "alter", "index", "join", "left", "right", "inner",
        "outer", "on", "group", "by", "order", "having", "limit", "offset", "as", "and",
        "or", "not", "null", "distinct", "union", "case", "when", "then", "else", "end",
    )

    private fun specFor(language: String?): LangSpec? = when (language?.lowercase()) {
        "kotlin", "kts", "kt", "gradle" -> LangSpec(KOTLIN_KEYWORDS, listOf("//"), "/*" to "*/", tripleQuote = true)
        "java" -> LangSpec(JAVA_KEYWORDS, listOf("//"), "/*" to "*/", tripleQuote = true)
        "js", "javascript", "ts", "typescript", "jsx", "tsx" ->
            LangSpec(JS_KEYWORDS, listOf("//"), "/*" to "*/", backtickString = true)
        "python", "py" -> LangSpec(PYTHON_KEYWORDS, listOf("#"), tripleQuote = true)
        "sh", "shell", "bash", "zsh", "console" -> LangSpec(SHELL_KEYWORDS, listOf("#"), singleQuoteString = true)
        "sql" -> LangSpec(SQL_KEYWORDS, listOf("--"), "/*" to "*/", singleQuoteString = true)
        "json", "json5" -> LangSpec(emptySet(), emptyList())
        "xml", "html", "svg" -> LangSpec(emptySet(), emptyList(), "<!--" to "-->")
        else -> null
    }

    /** 把 [base] 原样复制一遍并叠加上色 span；语言不认识时直接返回 [base]。 */
    fun highlight(base: AnnotatedString, language: String?, isDark: Boolean): AnnotatedString {
        val spec = specFor(language) ?: return base
        val source = base.text
        if (source.isBlank()) return base
        val colors = palette(isDark)
        val spans = tokenize(source, spec, colors)
        if (spans.isEmpty()) return base
        return buildAnnotatedString {
            append(base)
            spans.forEach { (start, end, color) ->
                if (start < end) addStyle(SpanStyle(color = color), start, end)
            }
        }
    }

    private fun palette(isDark: Boolean): Map<Kind, Color> = if (isDark) {
        mapOf(
            Kind.KEYWORD to Color(0xFFC678DD),
            Kind.STRING to Color(0xFF98C379),
            Kind.COMMENT to Color(0xFF7F848E),
            Kind.NUMBER to Color(0xFFD19A66),
            Kind.FUNCTION to Color(0xFF61AFEF),
        )
    } else {
        mapOf(
            Kind.KEYWORD to Color(0xFFA626A4),
            Kind.STRING to Color(0xFF50A14F),
            Kind.COMMENT to Color(0xFFA0A1A7),
            Kind.NUMBER to Color(0xFF986801),
            Kind.FUNCTION to Color(0xFF4078F2),
        )
    }

    private fun tokenize(source: String, spec: LangSpec, colors: Map<Kind, Color>): List<Triple<Int, Int, Color>> {
        val out = ArrayList<Triple<Int, Int, Color>>()
        val n = source.length
        var i = 0
        while (i < n) {
            val c = source[i]

            // 块注释
            val block = spec.blockComment
            if (block != null && source.startsWith(block.first, i)) {
                val end = source.indexOf(block.second, i + block.first.length)
                val stop = if (end < 0) n else end + block.second.length
                out += Triple(i, stop, colors.getValue(Kind.COMMENT))
                i = stop
                continue
            }

            // 行注释
            val lineMark = spec.lineComments.firstOrNull { source.startsWith(it, i) }
            if (lineMark != null) {
                val end = source.indexOf('\n', i).let { if (it < 0) n else it }
                out += Triple(i, end, colors.getValue(Kind.COMMENT))
                i = end
                continue
            }

            // 字符串：三引号 / 反引号 / 单双引号
            if (spec.tripleQuote && (source.startsWith("\"\"\"", i) || source.startsWith("'''", i))) {
                val mark = source.substring(i, i + 3)
                val end = source.indexOf(mark, i + 3)
                val stop = if (end < 0) n else end + 3
                out += Triple(i, stop, colors.getValue(Kind.STRING))
                i = stop
                continue
            }
            val isStringStart = c == '"' || (c == '\'' && spec.singleQuoteString) || (c == '`' && spec.backtickString)
            if (isStringStart) {
                var j = i + 1
                while (j < n) {
                    if (source[j] == '\\' && j + 1 < n) {
                        j += 2
                        continue
                    }
                    if (source[j] == c) {
                        j++
                        break
                    }
                    if (source[j] == '\n' && c != '`') break
                    j++
                }
                out += Triple(i, j, colors.getValue(Kind.STRING))
                i = j
                continue
            }

            // 数字
            if (c.isDigit() && (i == 0 || !source[i - 1].isLetterOrDigit())) {
                var j = i
                while (j < n && (source[j].isLetterOrDigit() || source[j] == '.' || source[j] == '_')) j++
                out += Triple(i, j, colors.getValue(Kind.NUMBER))
                i = j
                continue
            }

            // 标识符 / 关键字
            if (c.isLetter() || c == '_') {
                var j = i
                while (j < n && (source[j].isLetterOrDigit() || source[j] == '_')) j++
                val word = source.substring(i, j)
                val lower = word.lowercase()
                val color = when {
                    spec.keywords.any { it.equals(word, ignoreCase = true) } -> colors.getValue(Kind.KEYWORD)
                    // 后面紧跟 '(' 当作函数/类型调用
                    j < n && source[j] == '(' -> colors.getValue(Kind.FUNCTION)
                    // SQL 关键字大小写不敏感
                    spec.keywords === SQL_KEYWORDS && lower in SQL_KEYWORDS -> colors.getValue(Kind.KEYWORD)
                    else -> null
                }
                if (color != null) out += Triple(i, j, color)
                i = j
                continue
            }

            i++
        }
        return out
    }
}
