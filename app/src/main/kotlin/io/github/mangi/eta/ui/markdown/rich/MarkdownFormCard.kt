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
import io.github.mangi.eta.ui.markdown.MarkdownStyle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/** 表单提交出口：由聊天界面注入，提交即发一条用户消息。 */
internal val LocalRichFormSubmitter = androidx.compose.runtime.compositionLocalOf<((String) -> Unit)?> { null }

/**
 * 交互表单卡片：Agent 在对话里直接甩一张表单，用户填完点提交，
 * 内容作为一条普通用户消息发回模型继续跑（不改消息协议）。
 */
@Composable
internal fun MarkdownFormCard(
    spec: InteractiveUiSpec,
    style: MarkdownStyle,
    modifier: Modifier = Modifier,
) {
    val submit = LocalRichFormSubmitter.current
    val answers = remember(spec) { mutableStateMapOf<String, String>() }
    var submitted by remember(spec) { mutableStateOf(false) }
    val cardShape = RoundedCornerShape(14.dp)

    // 默认值初始化
    remember(spec) {
        spec.controls.forEach { control ->
            when {
                control.kind == UiControlKind.Checkbox && control.defaultValues.isNotEmpty() ->
                    answers[control.id] = control.defaultValues.joinToString(", ")
                control.kind == UiControlKind.Slider ->
                    answers[control.id] = control.defaultValue ?: control.min.roundToInt().toString()
                !control.defaultValue.isNullOrBlank() -> answers[control.id] = control.defaultValue!!
            }
        }
        true
    }

    val missingRequired = spec.controls.any { it.required && answers[it.id].orEmpty().isBlank() }
    val summary = remember(answers.toMap(), spec) { RichFormParser.formatSubmission(spec, answers.toMap()) }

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
            when (control.kind) {
                UiControlKind.Radio -> ChoiceControl(control, style, answers, multi = false, enabled = !submitted)
                UiControlKind.Checkbox -> ChoiceControl(control, style, answers, multi = true, enabled = !submitted)
                UiControlKind.Slider -> SliderControl(control, style, answers, enabled = !submitted)
                UiControlKind.TextInput -> TextControl(control, style, answers, enabled = !submitted)
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (missingRequired) {
                Text(
                    text = "还有必填项没填",
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = style.secondaryColor,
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
                            missingRequired -> style.subtleBorderColor
                            else -> MiuixTheme.colorScheme.primary
                        }
                    )
                    .clickable(enabled = !submitted && !missingRequired) {
                        submitted = true
                        val target = submit ?: { text: String -> RichFormSubmitBus.submit(text) }
                        target(summary)
                    }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = when {
                        submitted -> "已提交"
                        else -> spec.submitLabel ?: "提交"
                    },
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = if (!submitted && !missingRequired) Color.White else style.secondaryColor,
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
    val selected = remember(answers.toMap(), control.id) {
        answers[control.id].orEmpty().split(", ").filter { it.isNotBlank() }.toSet()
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
                        answers[control.id] = next.joinToString(", ")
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
    val current = answers[control.id]?.toFloatOrNull()?.coerceIn(min, max) ?: min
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
