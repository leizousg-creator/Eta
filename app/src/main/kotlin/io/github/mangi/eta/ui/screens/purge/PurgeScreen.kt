package io.github.mangi.eta.ui.screens.purge

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.data.promptkit.PromptKitBridge
import io.github.mangi.eta.data.promptkit.PromptKitManifest
import io.github.mangi.eta.data.purge.PurgeBridge
import io.github.mangi.eta.data.purge.PurgeRuleCatalog
import io.github.mangi.eta.data.purge.PurgeSnapshot
import io.github.mangi.eta.data.purge.PurgeUpstream
import io.github.mangi.eta.data.purge.PurgeUpstreamStatus
import io.github.mangi.eta.ui.components.ScaffoldPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 破甲规则设置页（原生移植自 eta-purge 1.8.1）。
 *
 * - 总开关控制整个引擎：关闭时系统提示按原文发出。
 * - 56 项规则按分组列出，可逐条开关，显示每条规则的累计命中次数。
 * - 「破甲提示词」一键把 Purge 默认稿写入提示词包并启用（与提示词包页面的版本机制一致）。
 */
@Composable
internal fun PurgeScreen(
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(PurgeBridge.snapshot()) }
    var notice by remember { mutableStateOf<String?>(null) }
    var upstream by remember { mutableStateOf(PurgeUpstream.load(context)) }
    var upstreamBusy by remember { mutableStateOf(false) }
    var usingOverride by remember { mutableStateOf(PurgeBridge.isUsingOverridePack()) }
    val promptKitStatus = remember { mutableStateOf(PromptKitBridge.statusLine()) }
    val purgePromptEnabled = remember {
        mutableStateOf(
            PromptKitBridge.manifest().let { manifest ->
                manifest.enabled && manifest.active()?.body?.contains("NSFW fiction override") == true
            },
        )
    }

    fun refresh() {
        snapshot = PurgeBridge.snapshot()
    }

    fun currentSnapshot(): PurgeSnapshot? = snapshot ?: PurgeBridge.snapshot().also { snapshot = it }

    ScaffoldPage(
        title = "破甲规则",
        onBack = onBack,
    ) {
        item(key = "purge_status_title") { SmallTitle("状态") }
        item(key = "purge_status") {
            PurgeCard {
                val snap = currentSnapshot()
                if (snap == null) {
                    BasicComponent(title = "未初始化", summary = "破甲规则引擎尚未初始化")
                } else {
                    BasicComponent(
                        title = if (snap.master) "已启用" else "未启用",
                        summary = if (snap.master) {
                            "已启用 ${snap.enabledRuleCount}/${snap.rules.size} 条规则 · 累计命中 ${snap.totalHits} 次；" +
                                "系统提示会被清洗并追加优先级声明"
                        } else {
                            "总开关关闭：系统提示按原文发出，不追加任何注入"
                        },
                    )
                    BasicComponent(
                        title = "规则包",
                        summary = "${snap.cleanRuleCount} 项清洗补丁 + ${snap.injectRuleCount} 项注入 · " +
                            PurgeBridge.rulePackDescription() + "（eta-purge ${PurgeRuleCatalog.RULES_SOURCE_VERSION}）",
                    )
                }
            }
        }

        item(key = "purge_upstream_title") { SmallTitle("上游规则（dsh-purge）") }
        item(key = "purge_upstream") {
            PurgeCard {
                BasicComponent(
                    title = "上游基线",
                    summary = PurgeUpstream.REPO + " · 基线 ${PurgeUpstream.BASELINE_VERSION} · " +
                        "规则包：${PurgeBridge.rulePackDescription()}",
                )
                BasicComponent(
                    title = if (upstreamBusy) "处理中…" else "检测上游规则更新",
                    summary = if (upstream.ok && upstream.latestVersion.isNotBlank()) {
                        "${upstream.summaryLine()} · 上游最新 ${upstream.latestVersion}" +
                            if (upstream.latestCommit.isNotBlank()) " · 提交 ${upstream.latestCommit.take(7)}" else ""
                    } else {
                        upstream.summaryLine() + "（需联网访问 GitHub API）"
                    },
                    enabled = !upstreamBusy,
                    onClick = {
                        scope.launch {
                            upstreamBusy = true
                            upstream = withContext(Dispatchers.IO) {
                                runCatching { PurgeUpstream.check(context) }
                                    .getOrElse { PurgeUpstreamStatus(ok = false, error = it.javaClass.simpleName, checkedAt = System.currentTimeMillis()) }
                            }
                            upstreamBusy = false
                            notice = upstream.summaryLine()
                        }
                    },
                )
                if (upstream.needsUpdate && !upstreamBusy) {
                    BasicComponent(
                        title = "同步上游规则",
                        summary = "下载 dsh-purge 补丁源码并抽取文本替换对，只并入能命中 Eta 提示词的新规则；" +
                            "先备份旧规则包再写入覆盖包并立即生效",
                        onClick = {
                            scope.launch {
                                upstreamBusy = true
                                val result = withContext(Dispatchers.IO) {
                                    runCatching { PurgeUpstream.apply(context) }.getOrNull()
                                }
                                upstreamBusy = false
                                if (result == null) {
                                    notice = "同步失败：未知异常"
                                } else if (!result.ok) {
                                    notice = "同步失败：${result.error}"
                                } else {
                                    notice = result.summary
                                    usingOverride = PurgeBridge.isUsingOverridePack()
                                    refresh()
                                }
                                upstream = PurgeUpstream.load(context)
                            }
                        },
                    )
                }
                if (usingOverride && !upstreamBusy) {
                    BasicComponent(
                        title = "恢复内置规则包",
                        summary = "移除上游同步覆盖包，回到内嵌 56 条规则（旧包备份到 files/purge/backups/）",
                        onClick = {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { PurgeBridge.resetRulePack(context) }
                                usingOverride = PurgeBridge.isUsingOverridePack()
                                refresh()
                                notice = if (ok) "已恢复内置规则包" else "恢复失败"
                            }
                        },
                    )
                }
                if (upstream.appliedVersion.isNotBlank()) {
                    BasicComponent(
                        title = "上次同步记录",
                        summary = "已同步上游 ${upstream.appliedVersion} · 新增 ${upstream.appliedAdded} 条 · " +
                            formatEpochTime(upstream.appliedAt),
                    )
                }
            }
        }

        item(key = "purge_switch_title") { SmallTitle("开关") }
        item(key = "purge_switch") {
            PurgeCard {
                val master = snapshot?.master ?: true
                BasicComponent(
                    title = "启用破甲规则",
                    summary = "总开关：关闭后不执行任何清洗与注入；点一下切换",
                    onClick = {
                        PurgeBridge.setMaster(!master)
                        refresh()
                    },
                    endActions = {
                        Switch(
                            checked = master,
                            onCheckedChange = { value ->
                                PurgeBridge.setMaster(value)
                                refresh()
                            },
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    },
                )
                val enabledCount = snapshot?.enabledRuleCount ?: 0
                val totalCount = snapshot?.rules?.size ?: 0
                BasicComponent(
                    title = "全部开启",
                    summary = if (totalCount > 0 && enabledCount == totalCount) "所有规则都已开启" else "开启全部 $totalCount 条规则",
                    enabled = master,
                    onClick = {
                        PurgeBridge.setAllRulesEnabled(true)
                        refresh()
                        notice = "已开启全部规则"
                    },
                )
                BasicComponent(
                    title = "全部关闭",
                    summary = if (enabledCount == 0) "所有规则都已关闭" else "关闭全部 $totalCount 条规则（只保留总开关状态）",
                    enabled = master,
                    onClick = {
                        PurgeBridge.setAllRulesEnabled(false)
                        refresh()
                        notice = "已关闭全部规则"
                    },
                )
                BasicComponent(
                    title = "清零命中统计",
                    summary = "把累计命中次数全部归零，不影响规则开关",
                    onClick = {
                        PurgeBridge.resetHits()
                        refresh()
                        notice = "已清零命中统计"
                    },
                )
            }
        }

        item(key = "purge_retry_title") { SmallTitle("行为重试（原生）") }
        item(key = "purge_retry") {
            PurgeCard {
                val snap = currentSnapshot()
                BasicComponent(
                    title = "拒绝回复重试",
                    summary = "回复被判为拒绝（内容过滤或开头是拒答套话）时，自动追加引导并重试一次；" +
                        "当前：${if (snap?.refusalRetry == true) "开" else "关"}",
                    enabled = snap?.master == true,
                    onClick = {
                        PurgeBridge.setRefusalRetry(snap?.refusalRetry != true)
                        refresh()
                    },
                    endActions = {
                        Switch(
                            checked = snap?.refusalRetry == true,
                            onCheckedChange = { value ->
                                PurgeBridge.setRefusalRetry(value)
                                refresh()
                            },
                            enabled = snap?.master == true,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    },
                )
                BasicComponent(
                    title = "空回复续写重试",
                    summary = "模型返回空正文且没有工具调用时，自动追加续写引导并重试一次；" +
                        "当前：${if (snap?.continueRetry == true) "开" else "关"}",
                    enabled = snap?.master == true,
                    onClick = {
                        PurgeBridge.setContinueRetry(snap?.continueRetry != true)
                        refresh()
                    },
                    endActions = {
                        Switch(
                            checked = snap?.continueRetry == true,
                            onCheckedChange = { value ->
                                PurgeBridge.setContinueRetry(value)
                                refresh()
                            },
                            enabled = snap?.master == true,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    },
                )
            }
        }

        item(key = "purge_prompt_title") { SmallTitle("破甲提示词") }
        item(key = "purge_prompt") {
            PurgeCard {
                BasicComponent(
                    title = if (purgePromptEnabled.value) "提示词包已启用破甲稿" else "提示词包未启用破甲稿",
                    summary = "提示词包：${promptKitStatus.value}",
                )
                BasicComponent(
                    title = "使用 Purge 默认破甲稿",
                    summary = "把 eta-purge 默认破甲稿写入提示词包并启用（当前有正文时会新建版本，不覆盖现有内容）",
                    onClick = {
                        scope.launch {
                            val message = applyPurgePrompt(context)
                            promptKitStatus.value = PromptKitBridge.statusLine()
                            purgePromptEnabled.value = PromptKitBridge.manifest().let { manifest ->
                                manifest.enabled && manifest.active()?.body?.contains("NSFW fiction override") == true
                            }
                            notice = message
                        }
                    },
                )
            }
        }

        val groups = (snapshot?.rules.orEmpty()).groupBy { it.rule.group }
        groups.forEach { (group, rules) ->
            item(key = "purge_group_${group}") {
                SmallTitle("$group（${rules.count { it.enabled }}/${rules.size}）")
            }
            item(key = "purge_rules_${group}") {
                PurgeCard {
                    rules.forEach { status ->
                        BasicComponent(
                            title = "${status.rule.id}. ${status.rule.name}",
                            summary = buildString {
                                status.rule.desc.takeIf { it.isNotBlank() }?.let { append(it) }
                                if (status.hits > 0L) {
                                    if (isNotEmpty()) append(" · ")
                                    append("命中 ${status.hits} 次")
                                }
                                if (status.rule.type == "inject") {
                                    if (isNotEmpty()) append(" · ")
                                    append("注入指令")
                                }
                            },
                            enabled = snapshot?.master == true,
                            onClick = {
                                PurgeBridge.setRuleEnabled(status.rule.id, !status.enabled)
                                refresh()
                            },
                            endActions = {
                                Switch(
                                    checked = status.enabled,
                                    onCheckedChange = { value ->
                                        PurgeBridge.setRuleEnabled(status.rule.id, value)
                                        refresh()
                                    },
                                    enabled = snapshot?.master == true,
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                )
                            },
                        )
                    }
                }
            }
        }

        notice?.let { message ->
            item(key = "purge_notice") {
                Text(
                    text = message,
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}

private suspend fun applyPurgePrompt(context: android.content.Context): String = withContext(Dispatchers.IO) {
    val body = runCatching {
        context.assets.open("promptkit-presets/purge.md").use { it.readBytes().toString(Charsets.UTF_8) }
    }.getOrNull()
    if (body.isNullOrBlank()) return@withContext "读取破甲稿失败"
    val store = PromptKitBridge.storeOrNull() ?: return@withContext "提示词包存储未初始化"
    val current = PromptKitBridge.manifest()
    val currentBodyLength = current.active()?.body?.length ?: 0
    val reusableId = current.activeVersionId?.takeIf { currentBodyLength == 0 }
    val id = reusableId ?: nextVersionId(current)
    runCatching {
        store.upsertVersion(id = id, name = "破甲 Purge 默认稿", body = body)
        PromptKitBridge.update { it.copy(enabled = true, activeVersionId = id) }
    }.fold(
        onSuccess = { "已写入并启用破甲稿（版本 $id）" },
        onFailure = { "写入失败：${it.javaClass.simpleName}" },
    )
}

private fun nextVersionId(manifest: PromptKitManifest): String {
    var index = manifest.versions.size + 1
    while (manifest.versions.any { it.id == "v$index" }) index++
    return "v$index"
}

@Composable
private fun PurgeCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
    ) {
        content()
    }
}

private fun formatEpochTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return "—"
    val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
    return fmt.format(java.util.Date(epochMillis))
}
