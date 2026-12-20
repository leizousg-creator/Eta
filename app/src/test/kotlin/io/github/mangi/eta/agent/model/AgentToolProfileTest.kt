package io.github.mangi.eta.agent.model

import io.github.mangi.eta.agent.model.catalog.AgentToolCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentToolProfileTest {
    @Test
    fun fromWireValueDefaultsToAllAndParsesKnownValues() {
        assertEquals(AgentToolProfile.ALL, AgentToolProfile.fromWireValue(null))
        assertEquals(AgentToolProfile.ALL, AgentToolProfile.fromWireValue(""))
        assertEquals(AgentToolProfile.ALL, AgentToolProfile.fromWireValue("unknown"))
        assertEquals(AgentToolProfile.FOCUS_DEV, AgentToolProfile.fromWireValue("focus_dev"))
        assertEquals(AgentToolProfile.PURE_CHAT, AgentToolProfile.fromWireValue("PURE_CHAT"))
    }

    @Test
    fun focusDevKeepsCoreDevToolsAndStripsGuiDeviceWebAndPhoneTools() {
        val full = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            deviceDirectTools = true,
            deviceSensitiveReadTools = true,
            deviceSensitiveActionTools = true,
            skillGitHubDiscovery = true,
            skillGitHubInstall = true,
            memoryTools = true,
        ).apply {
            put(toolJson("subagent"))
            put(toolJson("mcp_demo_tool"))
            put(toolJson("mcp_search_tools"))
            put(toolJson("mcp_call_tool"))
            put(toolJson("prompt_kit"))
            put(toolJson("conversation_history"))
        }

        val focusedNames = AgentToolProfile.FOCUS_DEV.filterTools(full).toolNames()
        assertTrue(focusedNames.containsAll(setOf(
            "read_file", "write_file", "edit_file", "stat_file", "list_directory", "glob_files", "grep_files",
            "read_image", "terminal", "terminal_job", "terminal_daemon",
            "subagent", "memory_get", "memory_write", "skills_list", "skills_read", "skills_read_resource",
            "prompt_kit", "conversation_history", "mcp_demo_tool", "mcp_search_tools", "mcp_call_tool",
        )))
        for (excluded in listOf(
            "observe_screen", "launch_app", "tap_element", "tap", "swipe", "type_text", "press_key",
            "device_info", "device_control", "calendar", "alarm", "note", "personal_search", "personal_activity",
            "web_search", "fetch_url", "browser_use", "browser_devtools", "get_current_context",
        )) {
            assertFalse("FOCUS_DEV 不应包含 $excluded", excluded in focusedNames)
        }
    }

    @Test
    fun pureChatReturnsEmptyAndAllPreservesInput() {
        val full = AgentToolCatalog.build(
            terminalTools = true,
            browserTools = true,
            skillGitHubDiscovery = false,
            skillGitHubInstall = false,
        )
        assertEquals(0, AgentToolProfile.PURE_CHAT.filterTools(full).length())
        assertEquals(full.toolNames(), AgentToolProfile.ALL.filterTools(full).toolNames())
    }

    private fun toolJson(name: String): JSONObject =
        JSONObject()
            .put("type", "function")
            .put("function", JSONObject().put("name", name))

    private fun JSONArray.toolNames(): Set<String> =
        (0 until length()).mapTo(mutableSetOf()) { index ->
            getJSONObject(index).getJSONObject("function").getString("name")
        }
}
