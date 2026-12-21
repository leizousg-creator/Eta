package io.github.mangi.eta.agent.question

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserQuestionModelsTest {
    private fun args(
        title: String = "实现方案确认",
        questions: List<JSONObject>,
    ): JSONObject = JSONObject()
        .put("title", title)
        .put("questions", JSONArray(questions))

    private fun question(
        id: String,
        text: String,
        options: List<JSONObject>,
        multiSelect: Boolean = false,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("question", text)
        .put("multi_select", multiSelect)
        .put("options", JSONArray(options))

    private fun option(label: String, desc: String = "", recommended: Boolean = false): JSONObject =
        JSONObject()
            .put("label", label)
            .put("description", desc)
            .put("recommended", recommended)

    @Test
    fun fromArgumentsJsonParsesAndSanitizesOptions() {
        val raw = args(
            questions = listOf(
                question(
                    id = "q_1",
                    text = "选哪个方案？",
                    options = listOf(
                        option("A. 先做时间戳", "最小改动", recommended = true),
                        option("B、先做引用追问"),
                        option("其他（自定义填写）"),
                    ),
                ),
            ),
        ).toString()

        val spec = UserQuestionPromptSpec.fromArgumentsJson(raw, promptIdOverride = "uq-test")
        assertNotNull(spec)
        spec!!
        assertEquals("uq-test", spec.promptId)
        assertEquals("实现方案确认", spec.title)
        assertEquals(1, spec.questions.size)
        val q = spec.questions.single()
        assertEquals("q_1", q.id)
        assertEquals("选哪个方案？", q.question)
        assertEquals(listOf("先做时间戳", "先做引用追问"), q.options.map { it.label })
        assertTrue(q.options.first().recommended)
        assertEquals("最小改动", q.options.first().description)
    }

    @Test
    fun fromArgumentsJsonRejectsInvalidInput() {
        val oneOption = args(
            questions = listOf(question("q1", "只有一个选项", listOf(option("唯一")))),
        ).toString()
        assertNull(UserQuestionPromptSpec.fromArgumentsJson(oneOption))

        val onlyOther = args(
            questions = listOf(question("q1", "只有其他", listOf(option("其他"), option("其他（自定义填写）")))),
        ).toString()
        assertNull(UserQuestionPromptSpec.fromArgumentsJson(onlyOther))

        assertNull(UserQuestionPromptSpec.fromArgumentsJson("not json"))
        assertNull(UserQuestionPromptSpec.fromArgumentsJson("{}"))
    }

    @Test
    fun fromArgumentsJsonLimitsQuestionsAndOptions() {
        val manyQuestions = (1..6).map { i ->
            question("q$i", "问题$i", (1..9).map { j -> option("选项$j") })
        }
        val spec = UserQuestionPromptSpec.fromArgumentsJson(
            args(questions = manyQuestions).toString(),
            promptIdOverride = "uq-many",
        )!!
        assertEquals(4, spec.questions.size)
        assertEquals(6, spec.questions.first().options.size)
        assertEquals("q1", spec.questions.first().id)
    }

    @Test
    fun encodeDecodeRoundTripPreservesSpec() {
        val spec = UserQuestionPromptSpec(
            promptId = "uq-1",
            title = "方案选择",
            questions = listOf(
                UserQuestionItem(
                    id = "q1",
                    question = "选哪个？",
                    multiSelect = true,
                    options = listOf(
                        UserQuestionOption(label = "时间戳", description = "底部时间", recommended = true),
                        UserQuestionOption(label = "引用追问"),
                    ),
                ),
            ),
        )
        val decoded = UserQuestionPromptSpec.decode(spec.encode())
        assertEquals(spec, decoded)
        assertNull(UserQuestionPromptSpec.decode("{\"_type\":\"other\"}"))
        assertNull(UserQuestionPromptSpec.decode("bad"))
        assertNull(UserQuestionPromptSpec.decode(null))
    }

    @Test
    fun formatSingleQuestionReplyUsesChoicePrefix() {
        val spec = UserQuestionPromptSpec(
            promptId = "uq-1",
            questions = listOf(
                UserQuestionItem(
                    id = "q1",
                    question = "选哪个？",
                    options = listOf(
                        UserQuestionOption(label = "时间戳"),
                        UserQuestionOption(label = "引用追问"),
                    ),
                ),
            ),
        )
        val reply = formatUserQuestionAnswers(
            spec,
            mapOf("q1" to UserQuestionAnswerDraft(selectedIndices = setOf(1))),
        )
        assertEquals("我选择：B：引用追问", reply.messageToAgent)
        assertEquals("B：引用追问", reply.summaryText)
    }

    @Test
    fun formatMultiQuestionAndOtherAnswers() {
        val spec = UserQuestionPromptSpec(
            promptId = "uq-1",
            questions = listOf(
                UserQuestionItem(
                    id = "q1",
                    question = "第一题",
                    options = listOf(UserQuestionOption(label = "甲"), UserQuestionOption(label = "乙")),
                ),
                UserQuestionItem(
                    id = "q2",
                    question = "第二题",
                    multiSelect = true,
                    options = listOf(UserQuestionOption(label = "丙"), UserQuestionOption(label = "丁")),
                ),
                UserQuestionItem(
                    id = "q3",
                    question = "第三题",
                    options = listOf(UserQuestionOption(label = "戊"), UserQuestionOption(label = "己")),
                ),
            ),
        )
        val reply = formatUserQuestionAnswers(
            spec,
            mapOf(
                "q1" to UserQuestionAnswerDraft(selectedIndices = setOf(0)),
                "q2" to UserQuestionAnswerDraft(
                    selectedIndices = setOf(0, 1),
                    otherSelected = true,
                    otherText = "自定义内容",
                ),
            ),
        )
        val lines = reply.messageToAgent.split("\n\n")
        assertEquals(3, lines.size)
        assertEquals("1. 第一题\n→ A：甲", lines[0])
        assertEquals("2. 第二题\n→ A：丙；B：丁；C（其他）：自定义内容", lines[1])
        assertEquals("3. 第三题\n→ （已跳过）", lines[2])
        assertEquals("A：甲 | A：丙；B：丁；C（其他）：自定义内容 | （已跳过）", reply.summaryText)
    }

    @Test
    fun otherOptionIncompleteWhenTextBlank() {
        val incomplete = UserQuestionAnswerDraft(otherSelected = true, otherText = "  ")
        assertFalse(incomplete.isComplete())
        assertTrue(UserQuestionAnswerDraft(otherSelected = true, otherText = "方案X").isComplete())
        assertTrue(UserQuestionAnswerDraft(selectedIndices = setOf(0)).isComplete())
        assertFalse(UserQuestionAnswerDraft().isComplete())
    }

    @Test
    fun toolExecutorEncodesSpecInCommand() {
        val result = UserQuestionToolExecutor.execute(
            args(
                questions = listOf(
                    question(
                        "q1",
                        "选哪个？",
                        listOf(option("A"), option("B")),
                    ),
                ),
            ),
        )
        val payload = JSONObject(result.content)
        assertTrue(payload.getBoolean("ok"))
        assertEquals("awaiting_user_selection", payload.getString("status"))
        val command = result.command ?: error("command should encode question spec")
        val spec = UserQuestionPromptSpec.decode(command)
        assertNotNull(spec)
        assertTrue(result.content.contains(spec!!.promptId))
        assertEquals("等待你在下方选择方案：**实现方案确认**", UserQuestionToolExecutor.awaitingSelectionFallbackText(command))
    }

    @Test
    fun toolExecutorRejectsInvalidArguments() {
        val result = UserQuestionToolExecutor.execute(JSONObject().put("questions", JSONArray()))
        val payload = JSONObject(result.content)
        assertFalse(payload.getBoolean("ok"))
        assertEquals("INVALID_ARGUMENT", payload.getString("code"))
        assertNull(result.command)
        assertEquals("等待你在下方选择方案…", UserQuestionToolExecutor.awaitingSelectionFallbackText("bad"))
    }

    @Test
    fun catalogAppendsToolSchema() {
        val target = JSONArray()
        AgentUserQuestionToolCatalog.appendTo(target)
        assertEquals(1, target.length())
        val fn = target.getJSONObject(0).getJSONObject("function")
        assertEquals("ask_user_question", fn.getString("name"))
        val required = fn.getJSONObject("parameters").getJSONArray("required")
        assertEquals("questions", required.getString(0))
    }
}
