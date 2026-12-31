package io.github.mangi.eta.agent.mcp.server

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.tool.AgentToolRequirements
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpServerToolPolicyTest {
    /** 新增本地工具时必须显式决定是否对外：要么归入分级，要么登记在这里的不对外清单。 */
    @Test
    fun everyLocalToolIsClassifiedOrExplicitlyExcluded() {
        val excluded = setOf(
            "app_functions",
            "memory_get", "memory_write", "character_memory_get", "character_memory_write",
            "mind_read", "mind_update", "mind_write_brief", "mind_forget",
            "skills_list", "skills_read", "skills_read_resource", "skills_list_curated",
            "skills_inspect_github", "skills_install_from_github", "generate_image",
            // Eta 本地提示词包管理与记忆/Skills 同类，只在本机 Agent 内使用，不对外开放。
            "prompt_kit",
            // 交互式选择卡只面向本机聊天界面，不对外通过 MCP 暴露。
            "ask_user_question",
            // 插件管理/校验/暂存与 Skills 管理同类，只在本机 Agent 内使用，不对外暴露。
            "plugin_list", "plugin_validate", "plugin_stage_install",
        )
        val unclassified = AgentToolRequirements.toolNames - McpServerToolPolicy.classifiedToolNames - excluded
        assertEquals(emptySet<String>(), unclassified)
        excluded.forEach { assertNull(it, McpServerToolPolicy.tierOf(it)) }
    }

    @Test
    fun toolResultMapsErrorsAndDataUrlImages() {
        val result = McpServerToolBridge.toCallToolResult(
            AgentModelClient.ToolResult(
                content = JSONObject().put("ok", false).put("code", "NO_OBSERVATION").toString(),
                images = listOf(
                    AgentModelClient.ModelImage(reference = "data:image/png;base64,AAAA", mimeType = "image/png", bytes = 3),
                    AgentModelClient.ModelImage(reference = "/sdcard/a.png", mimeType = "image/png", bytes = 3),
                ),
            ),
        )
        assertTrue(result.getBoolean("isError"))
        val content = result.getJSONArray("content")
        assertEquals(3, content.length())
        assertEquals("NO_OBSERVATION", JSONObject(content.getJSONObject(0).getString("text")).getString("code"))
        assertEquals("image", content.getJSONObject(1).getString("type"))
        assertEquals("image/png", content.getJSONObject(1).getString("mimeType"))
        assertEquals("AAAA", content.getJSONObject(1).getString("data"))
        assertEquals("text", content.getJSONObject(2).getString("type"))

        val ok = McpServerToolBridge.toCallToolResult(AgentModelClient.ToolResult("{\"ok\":true}"))
        assertFalse(ok.getBoolean("isError"))
    }
}
