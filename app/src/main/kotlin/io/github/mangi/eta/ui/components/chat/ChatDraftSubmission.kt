package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText

/** 同步发送入口确认受理后才清空；被拒绝或抛错时保留输入，供用户重试。 */
internal fun TextFieldState.submitDraftIfAccepted(submit: (String) -> Boolean): Boolean {
    val draft = text.toString()
    val accepted = submit(draft)
    if (accepted && text.toString() == draft) clearText()
    return accepted
}
