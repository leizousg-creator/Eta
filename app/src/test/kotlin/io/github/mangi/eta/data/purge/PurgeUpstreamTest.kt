package io.github.mangi.eta.data.purge

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PurgeUpstreamTest {
    @Test
    fun compareVersionHandlesVPrefixAndSegments() {
        assertTrue(PurgeUpstream.compareVersion("1.8.25", "1.8.24") > 0)
        assertTrue(PurgeUpstream.compareVersion("v1.9.0", "1.8.24") > 0)
        assertTrue(PurgeUpstream.compareVersion("1.8.24", "1.8.24") == 0)
        assertTrue(PurgeUpstream.compareVersion("1.8.23", "1.8.24") < 0)
        assertTrue(PurgeUpstream.compareVersion("2", "1.8.24") > 0)
    }

    @Test
    fun extractorReadsLiteralPairsAndSkipsCode() {
        val src = """
            export const patches = [
              { name: 'x', pattern: "第一段提示词文本", replace: "第一段改写" },
              { name: 'y', pattern: '第二段' + '提示词文本', replace: '' },
              { name: 'skip-ident', pattern: someVar, replace: "x" },
              { name: 'skip-fn', pattern: "(() => {})", replace: "x" },
              { name: 'code', pattern: "const x = 1", replace: "x" },
            ];
        """.trimIndent()
        val pairs = PurgeJsPairExtractor.extract(src)
        assertEquals(listOf("第一段提示词文本" to "第一段改写", "第二段提示词文本" to ""), pairs)
    }

    @Test
    fun extractorUnescapesAndKeepsShortOut() {
        val src = """pattern: "a\\nb", replace: "c" ; pattern: "long enough text", replace: "new\tline" """
        val pairs = PurgeJsPairExtractor.extract(src)
        assertEquals(1, pairs.size)
        assertEquals("long enough text" to "new\tline", pairs[0])
    }

    private fun basePack(): String = JSONArray()
        .put(
            JSONObject()
                .put("id", 1)
                .put("key", "k1")
                .put("group", "身份")
                .put("name", "内置一")
                .put("desc", "d")
                .put("type", "clean")
                .put("pattern", "p1")
                .put("replacement", "r1"),
        )
        .put(
            JSONObject()
                .put("id", 2)
                .put("key", "k2")
                .put("group", "身份")
                .put("name", "内置二")
                .put("desc", "d")
                .put("type", "clean")
                .put("pattern", "p2")
                .put("replacement", "r2"),
        )
        .toString()

    @Test
    fun mergeRulesAppendsMatchingNewRulesWithNextIds() {
        val pairs = listOf(
            "p1" to "r1", // 已存在 → 去重
            "命中参考文本的新提示词" to "改写一",
            "不在参考文本里的提示词" to "改写二",
            "又一条命中参考文本的提示词" to "改写三",
        )
        val result = PurgeUpstream.mergeRules(basePack(), pairs, "提示词里的正文 命中参考文本的新提示词 / 又一条命中参考文本的提示词", "1.8.25")
        assertEquals(4, result.extracted)
        assertEquals(2, result.added)
        // eta-purge 先按参考文本过滤再去重，所以已在包内的 "p1" 也计入未命中参考文本
        assertEquals(2, result.skippedNoMatch)
        assertEquals(4, result.total)
        val out = JSONArray(result.packJson)
        assertEquals(listOf(1, 2, 3, 4), (0 until out.length()).map { out.getJSONObject(it).getInt("id") })
        val added = out.getJSONObject(2)
        assertEquals("upstream.0", added.getString("key"))
        assertEquals("上游", added.getString("group"))
        assertEquals("clean", added.getString("type"))
        assertEquals("命中参考文本的新提示词", added.getString("name"))
        assertEquals("改写一", added.getString("replacement"))
        assertTrue(added.getString("desc").contains("1.8.25"))
        // pattern 用正则字面量转义，特殊字符按字面匹配
        val pattern = java.util.regex.Pattern.compile(added.getString("pattern"))
        assertTrue(pattern.matcher("命中参考文本的新提示词").find())
        assertEquals("upstream.1", out.getJSONObject(3).getString("key"))
    }

    @Test
    fun mergeRulesEmptyEtaRefKeepsAllAndRespectsCap() {
        val base = JSONArray().put(JSONObject().put("id", 255).put("pattern", "a").put("replacement", "b"))
        val result = PurgeUpstream.mergeRules(
            base.toString(),
            listOf("第一条新规则文本" to "x", "第二条新规则文本" to "y"),
            "",
            "1.8.25",
        )
        assertEquals(1, result.added)
        assertEquals(2, result.total)
        assertEquals(0, result.skippedNoMatch)
    }

    @Test
    fun mergeRulesAcceptsWrappedRulesObject() {
        val wrapped = JSONObject().put("rules", JSONArray(basePack())).toString()
        val result = PurgeUpstream.mergeRules(wrapped, listOf("命中参考文本的新提示词" to "改写"), "命中参考文本的新提示词", "1.8.25")
        assertEquals(1, result.added)
        assertEquals(3, result.total)
    }

    @Test
    fun bundledEtaPromptRefAssetContainsForkPromptAnchors() {
        val wd = System.getProperty("user.dir") ?: "."
        val file = listOf(
            java.io.File(wd, "app/src/main/assets/purge/eta_prompt_ref.txt"),
            java.io.File(wd, "src/main/assets/purge/eta_prompt_ref.txt"),
        ).first { it.exists() }
        val text = file.readText(Charsets.UTF_8)
        assertTrue(text.contains("observe_screen"))
        assertTrue(text.length > 10_000)
        assertFalse(text.isBlank())
    }
}
