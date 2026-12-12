package io.github.mangi.eta.ui.markdown.rich

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.components.LocalChatMessageIdentity
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * 交互表单卡片：Agent 在对话里直接甩一张表单，用户填完点提交，
 * 内容作为一条普通用户消息发回模型继续跑（不改消息协议）。
 */
@Composable
internal fun MarkdownFormCard(
    spec: InteractiveUiSpec,
    style: MarkdownStyle,
    blockOffset: Int,
    submissionLocked: Boolean,
    modifier: Modifier = Modifier,
) {
    val host = LocalRichFormSubmitHost.current
    val identity = LocalChatMessageIdentity.current
    val cardShape = RoundedCornerShape(14.dp)
    // 会话身份一致性：卡片渲染时绑定的会话必须与宿主当前会话一致，
    // 否则（切会话瞬间/身份失效）按无宿主处理，禁止提交，避免答案串到错误会话。
    val hostMatchesIdentity = host != null &&
        identity != null &&
        !identity.conversationId.isNullOrBlank() &&
        identity.conversationId == host.conversationId

    // 稳定键：会话 + 消息 + 块(id/offset) + 表单指纹；无身份（非聊天预览）退回临时模式，仅内存。
    val stableKey = remember(spec, identity, blockOffset) {
        FormSubmissionKeys.stableKey(
            conversationId = identity?.conversationId,
            messageId = identity?.messageId,
            blockId = spec.id,
            blockOffset = blockOffset,
            specFingerprint = FormSubmissionKeys.fingerprint(spec),
        )
    }
    val positionalKey = stableKey ?: "form-transient-$blockOffset"
    val repository = host?.repository
    val restored = remember(positionalKey) {
        val saved = stableKey?.let { repository?.answersJson(it) }
        if (saved != null) RichFormAnswers.decode(saved) else RichFormAnswers.initial(spec)
    }
    val answers = remember(positionalKey, restored) { mutableStateMapOf<String, String>().apply { putAll(restored) } }
    // 已提交状态只能来自会话仓库（宿主实例内稳定）；临时模式不允许预先锁定。
    var submitted by remember(positionalKey) {
        mutableStateOf(stableKey != null && repository?.record(stableKey)?.submitted == true)
    }
    var submitting by remember(positionalKey) { mutableStateOf(false) }
    var error by remember(positionalKey) { mutableStateOf<String?>(null) }

    // 答案变化时写回仓库（覆盖保存；submitted 标志由仓库保留）。
    androidx.compose.runtime.LaunchedEffect(answers.toMap()) {
        val key = stableKey ?: return@LaunchedEffect
        repository?.saveAnswers(key, RichFormAnswers.encode(answers.toMap()))
    }

    val missingRequired = spec.controls.any {
        it.required && when (it.kind) {
            UiControlKind.Checkbox -> RichFormAnswers.checkboxValues(answers[it.id]).isEmpty()
            else -> answers[it.id].orEmpty().isBlank()
        }
    }
    val validationError = remember(answers.toMap(), spec) { RichFormAnswers.validationError(spec, answers.toMap()) }
    val summary = remember(answers.toMap(), spec) { RichFormParser.formatSubmission(spec, answers.toMap()) }

    // 提交禁用条件：已提交（去重）、提交中、校验失败、无宿主，或会话当前被锁定。
    val submitDisabled =
        submitted || submitting || submissionLocked || host == null || !hostMatchesIdentity || validationError != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(style.codeBackground, cardShape)
            .border(0.5.dp, style.subtleBorderColor, cardShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = spec.title,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
            color = style.strongColor,
        )
        if (!spec.description.isNullOrBlank()) {
            Text(
                text = spec.description,
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, lineHeight = 17.sp),
                color = style.secondaryColor,
            )
        }

        spec.controls.forEach { control ->
            val controlsEnabled = !submitted && !submitting
            when (control.kind) {
                UiControlKind.Radio -> ChoiceControl(control, style, answers, multi = false, enabled = controlsEnabled)
                UiControlKind.Checkbox -> ChoiceControl(control, style, answers, multi = true, enabled = controlsEnabled)
                UiControlKind.Slider -> SliderControl(control, style, answers, enabled = controlsEnabled)
                UiControlKind.TextInput -> TextControl(control, style, answers, enabled = controlsEnabled)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            val hintText = when {
                error != null -> error!!
                validationError != null -> validationError!!
                missingRequired -> "还有必填项没填"
                host == null || !hostMatchesIdentity -> "当前不在聊天会话中，无法提交"
                else -> null
            }
            if (hintText != null) {
                Text(
                    text = hintText,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = if (error != null) MiuixTheme.colorScheme.error else style.secondaryColor,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        when {
                            submitted -> style.subtleBorderColor
                            submitDisabled || missingRequired -> style.subtleBorderColor
                            else -> MiuixTheme.colorScheme.primary
                        }
                    )
                    .clickable(enabled = !submitDisabled && !missingRequired) {
                        error = null
                        when (val decision = FormSubmissionGate.evaluate(host, alreadySubmitted = submitted)) {
                            FormSubmissionGate.Decision.Deduped -> {
                                submitted = true
                            }
                            is FormSubmissionGate.Decision.Rejected -> {
                                error = decision.reason
                            }
                            FormSubmissionGate.Decision.Proceed -> {
                                submitting = true
                                val accepted = host?.submit(summary) == true
                                submitting = false
                                if (accepted) {
                                    submitted = true
                                    stableKey?.let { key ->
                                        repository?.markSubmitted(key, RichFormAnswers.encode(answers.toMap()))
                                    }
                                } else {
                                    error = "提交失败，请稍后重试"
                                }
                            }
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = when {
                        submitted -> "已提交"
                        submitting -> "提交中…"
                        else -> spec.submitLabel ?: "提交"
                    },
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = if (!submitDisabled && !missingRequired) Color.White else style.secondaryColor,
                )
            }
        }
    }
}

@Composable
private fun ChoiceControl(
    control: UiControlSpec,
    style: MarkdownStyle,
    answers: MutableMap<String, String>,
    multi: Boolean,
    enabled: Boolean,
) {
    val selected = remember(answers.toMap(), control.id, multi) {
        val answer = answers[control.id]
        if (multi) RichFormAnswers.checkboxValues(answer).toSet()
        else answer?.takeIf { it.isNotBlank() }?.let(::setOf).orEmpty()
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ControlLabel(control, style)
        control.options.forEach { option ->
            val checked = option.value in selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled) {
                        val next = if (multi) {
                            if (checked) selected - option.value else selected + option.value
                        } else {
                            setOf(option.value)
                        }
                        answers[control.id] = if (multi) {
                            RichFormAnswers.encodeCheckbox(next)
                        } else {
                            next.firstOrNull().orEmpty()
                        }
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Indicator(checked = checked, multi = multi, style = style)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = option.label,
                    style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
                    color = style.textColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Indicator(checked: Boolean, multi: Boolean, style: MarkdownStyle) {
    val accent = MiuixTheme.colorScheme.primary
    val shape = if (multi) RoundedCornerShape(4.dp) else CircleShape
    Box(
        modifier = Modifier
            .size(16.dp)
            .clip(shape)
            .background(if (checked) accent else Color.Transparent)
            .border(1.dp, if (checked) accent else style.subtleBorderColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Box(
                modifier = Modifier
                    .size(if (multi) 8.dp else 6.dp)
                    .clip(shape)
                    .background(Color.White),
            )
        }
    }
}

@Composable
private fun ControlLabel(control: UiControlSpec, style: MarkdownStyle) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = control.label,
            style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
            color = style.textColor,
        )
        if (control.required) {
            Text(
                text = " *",
                style = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp),
                color = MiuixTheme.colorScheme.error,
            )
        }
        if (!control.description.isNullOrBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(
                text = control.description,
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = style.secondaryColor,
            )
        }
    }
}

@Composable
private fun TextControl(
    control: UiControlSpec,
    style: MarkdownStyle,
    answers: MutableMap<String, String>,
    enabled: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ControlLabel(control, style)
        val value = answers[control.id].orEmpty()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(style.quoteBackground)
                .border(0.5.dp, style.subtleBorderColor, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            if (value.isEmpty() && !control.placeholder.isNullOrBlank()) {
                Text(
                    text = control.placeholder,
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp),
                    color = style.markerColor,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = { if (enabled) answers[control.id] = it },
                textStyle = MiuixTheme.textStyles.footnote1.copy(fontSize = 12.5.sp, color = style.textColor),
                cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                enabled = enabled,
                minLines = if (control.multiline) 3 else 1,
                maxLines = if (control.multiline) 6 else 1,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SliderControl(
    control: UiControlSpec,
    style: MarkdownStyle,
    answers: MutableMap<String, String>,
    enabled: Boolean,
) {
    val min = control.min
    val max = control.max.takeIf { it > min } ?: (min + 100f)
    val current = answers[control.id]?.toFloatOrNull()
        ?.takeIf { it.isFinite() }
        ?.coerceIn(min, max) ?: min
    var widthPx by remember { mutableStateOf(1f) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ControlLabel(control, style)
            Spacer(Modifier.weight(1f))
            Text(
                text = "${current.roundToInt()}${control.unit.orEmpty()}",
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                color = style.strongColor,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(enabled, min, max) {
                    if (!enabled) return@pointerInput
                    detectHorizontalDragGestures { change, _ ->
                        widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val ratio = (change.position.x / widthPx).coerceIn(0f, 1f)
                        val next = min + (max - min) * ratio
                        answers[control.id] = next.roundToInt().toString()
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(style.subtleBorderColor),
            )
            val ratio = if (max > min) (current - min) / (max - min) else 0f
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio.coerceIn(0f, 1f))
                    .heightIn(min = 0.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(MiuixTheme.colorScheme.primary),
                )
            }
        }
    }
}
