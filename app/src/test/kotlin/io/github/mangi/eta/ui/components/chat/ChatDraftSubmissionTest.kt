package io.github.mangi.eta.ui.components.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDraftSubmissionTest {
    @Test
    fun rejectedSubmitRetainsDraftForRetry() {
        val state = TextFieldState("保留我")
        assertFalse(state.submitDraftIfAccepted { false })
        assertEquals("保留我", state.text.toString())
        assertTrue(state.submitDraftIfAccepted { it == "保留我" })
        assertEquals("", state.text.toString())
    }

    @Test
    fun draftTypedDuringSynchronousSubmitIsNotCleared() {
        val state = TextFieldState("原稿")
        assertTrue(state.submitDraftIfAccepted {
            state.setTextAndPlaceCursorAtEnd("新输入")
            true
        })
        assertEquals("新输入", state.text.toString())
    }
}
