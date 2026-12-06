package io.github.mangi.eta.ui.markdown.rich

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskStatusParserTest {

    @Test
    fun parsesStandardPayload() {
        val spec = TaskStatusParser.parse(
            """
            {"title":"整理相册","summary":"共 320 张","status":"running","progress":0.4,
             "steps":[{"title":"扫描","state":"completed"},{"title":"去重","detail":"正在比对","state":"running"}]}
            """.trimIndent()
        )
        requireNotNull(spec)
        assertEquals("整理相册", spec.title)
        assertEquals("共 320 张", spec.summary)
        assertEquals(TaskStepState.Running, spec.status)
        assertEquals(0.4f, spec.progress!!, 0.001f)
        assertEquals(2, spec.steps.size)
        assertEquals(TaskStepState.Completed, spec.steps[0].state)
        assertEquals("正在比对", spec.steps[1].detail)
    }

    @Test
    fun acceptsFieldAliasesAndPercentProgress() {
        val spec = TaskStatusParser.parse(
            """{"name":"部署","state":"done","progress":75,"tasks":["拉代码","跑测试"]}"""
        )
        requireNotNull(spec)
        assertEquals("部署", spec.title)
        assertEquals(TaskStepState.Completed, spec.status)
        assertEquals(0.75f, spec.progress!!, 0.001f)
        assertEquals(2, spec.steps.size)
        assertTrue(spec.steps.all { it.state == TaskStepState.Pending })
    }

    @Test
    fun missingTitleReturnsNull() {
        assertNull(TaskStatusParser.parse("""{"status":"running"}"""))
    }

    @Test
    fun brokenJsonReturnsNullInsteadOfThrowing() {
        assertNull(TaskStatusParser.parse("{not json"))
    }
}
