package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.mcp.McpCatalogTools
import io.github.mangi.eta.agent.model.catalog.AgentConversationToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentFileToolCatalog
import io.github.mangi.eta.agent.model.catalog.AgentTerminalToolCatalog
import io.github.mangi.eta.agent.subagent.AgentSubagentToolCatalog
import org.json.JSONArray

/**
 * 会话级工具场景档位（工作模式）。
 *
 * 在一次会话内稳定投影工具目录与系统提示前缀，避免逐轮动态增删工具击穿 KV Cache，
 * 同时让开发排错场景隔离无关手机控制、网页与公网工具噪声，让纯对话不背工具清单。
 */
internal enum class AgentToolProfile(val wireValue: String) {
    /** 全能助手：允许所有已开启工具。 */
    ALL("all"),

    /** 专注开发：仅暴露文件、终端、子代理、记忆、技能与 MCP 工具。 */
    FOCUS_DEV("focus_dev"),

    /** 纯对话：不暴露任何本地、MCP 或联网工具，用于极速纯问答。 */
    PURE_CHAT("pure_chat"),
    ;

    fun isToolAllowed(name: String): Boolean = when (this) {
        ALL -> true
        PURE_CHAT -> false
        FOCUS_DEV -> name in FOCUS_DEV_ALLOWED_TOOLS || isMcpToolName(name)
    }

    /** 系统提示里的模式声明；ALL 返回 null（保持原提示不变）。 */
    val promptHint: String?
        get() = when (this) {
            ALL -> null
            FOCUS_DEV -> "当前为开发模式：只提供文件、终端、子代理、记忆、技能与 MCP 工具；手机控制、网页浏览、个人数据与日程工具已关闭。不要编造或尝试调用未出现的工具。"
            PURE_CHAT -> "当前为纯对话模式：不提供任何工具，直接基于已有上下文回答用户；不要描述或假装调用工具。"
        }

    fun filterTools(tools: JSONArray): JSONArray = when (this) {
        ALL -> tools
        PURE_CHAT -> JSONArray()
        FOCUS_DEV -> JSONArray().also { filtered ->
            for (index in 0 until tools.length()) {
                val item = tools.optJSONObject(index) ?: continue
                val name = item.optJSONObject("function")?.optString("name").orEmpty()
                if (name.isNotBlank() && isToolAllowed(name)) {
                    filtered.put(item)
                }
            }
        }
    }

    companion object {
        val FOCUS_DEV_ALLOWED_TOOLS: Set<String> = buildSet {
            addAll(AgentFileToolCatalog.names)
            addAll(AgentTerminalToolCatalog.names)
            add("read_image")
            add(AgentSubagentToolCatalog.TOOL_NAME)
            add("memory_get")
            add("memory_write")
            add("skills_list")
            add("skills_read")
            add("skills_read_resource")
            add("skills_list_curated")
            add("prompt_kit")
            add("ask_user_question")
            add(AgentConversationToolCatalog.READ_HISTORY)
        }

        fun fromWireValue(raw: String?): AgentToolProfile =
            entries.firstOrNull { it.wireValue == raw?.trim()?.lowercase() } ?: ALL

        private fun isMcpToolName(name: String): Boolean =
            name.startsWith("mcp_") ||
                name == McpCatalogTools.SEARCH_TOOL ||
                name == McpCatalogTools.CALL_TOOL
    }
}
