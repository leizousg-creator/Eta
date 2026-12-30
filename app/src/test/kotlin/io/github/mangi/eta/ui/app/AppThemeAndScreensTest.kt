package io.github.mangi.eta.ui.app

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.browser.BrowserSessionRegistry
import io.github.mangi.eta.agent.overlay.AgentOverlayPhase
import io.github.mangi.eta.agent.overlay.AgentOverlayState
import io.github.mangi.eta.agent.overlay.AgentOverlayStatus
import io.github.mangi.eta.agent.overlay.ui.AgentResultCard
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceThemeMode
import io.github.mangi.eta.data.model.InputPredictionSettings
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.normalizeAppearanceDensityScale
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.BarBackdropOverhang
import io.github.mangi.eta.ui.components.chat.AgentChatInputBar
import io.github.mangi.eta.ui.components.chat.composer.composerScrollFade
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import io.github.mangi.eta.ui.model.AgentChatHomeUiState
import io.github.mangi.eta.ui.model.AgentContextUsageUi
import io.github.mangi.eta.ui.model.AgentHomeAction
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ComposerCallbacks
import io.github.mangi.eta.ui.model.ComposerPopupStatus
import io.github.mangi.eta.ui.model.ComposerPopupUiState
import io.github.mangi.eta.ui.model.ComposerTriggerKind
import io.github.mangi.eta.ui.model.ComposerUiState
import io.github.mangi.eta.ui.model.TokenUsageUi
import io.github.mangi.eta.ui.screens.home.AgentHomeScreen
import io.github.mangi.eta.ui.screens.settings.AppearanceSettingsScreen
import io.github.mangi.eta.ui.screens.settings.SettingsScreen
import io.github.mangi.eta.ui.model.AgentMemoryUiState
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.AgentSkillsUiState
import io.github.mangi.eta.ui.model.AgentToolsUiState
import io.github.mangi.eta.ui.model.PermissionHealthItemUi
import io.github.mangi.eta.ui.model.PermissionHealthUiState
import io.github.mangi.eta.ui.model.PermissionStatusUi
import io.github.mangi.eta.ui.model.SkillItemUi
import io.github.mangi.eta.ui.model.ToolGroupUi
import io.github.mangi.eta.ui.model.ToolItemUi
import io.github.mangi.eta.ui.navigation.NewProviderType
import io.github.mangi.eta.ui.screens.providers.CommunityCatalogScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderDetailScreen
import io.github.mangi.eta.ui.screens.providers.ModelProviderListScreen
import io.github.mangi.eta.ui.screens.backup.DataBackupScreen
import io.github.mangi.eta.ui.screens.browser.AgentBrowserScreen
import io.github.mangi.eta.ui.screens.characters.CharacterLibraryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterMemoryScreen
import io.github.mangi.eta.ui.screens.characters.CharacterPersonaScreen
import io.github.mangi.eta.ui.screens.enhance.SystemEnhanceScreen
import io.github.mangi.eta.ui.screens.mcp.McpServersScreen
import io.github.mangi.eta.ui.screens.memory.AgentMemoryScreen
import io.github.mangi.eta.ui.screens.permissions.PermissionHealthScreen
import io.github.mangi.eta.ui.screens.settings.AssistantOverlaySettingsScreen
import io.github.mangi.eta.ui.screens.settings.ConversationTitleSettingsScreen
import io.github.mangi.eta.ui.screens.settings.InputPredictionSettingsScreen
import io.github.mangi.eta.ui.screens.skills.AgentSkillsScreen
import io.github.mangi.eta.ui.screens.subagent.SubagentSettingsScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxEnvironmentScreen
import io.github.mangi.eta.ui.screens.terminal.LinuxFilesScreen
import io.github.mangi.eta.ui.screens.terminal.SharedFoldersScreen
import io.github.mangi.eta.ui.screens.terminal.WorkspaceScreen
import io.github.mangi.eta.ui.screens.tools.AgentToolsScreen
import io.github.mangi.eta.ui.screens.tools.WebToolsSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechOssScreen
import io.github.mangi.eta.ui.screens.voice.SpeechRecognitionScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSettingsScreen
import io.github.mangi.eta.ui.screens.voice.SpeechSynthesisScreen
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.state.CharacterLibraryStore
import io.github.mangi.eta.ui.state.CommunityCatalogStore
import io.github.mangi.eta.ui.state.description

@RunWith(RobolectricTestRunner::class)
@Config(application = EtaApp::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
class AppThemeAndScreensTest {

    @Test
    fun switchingThemeModePreservesStateAndUsesSystemDensity() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val baseDensity = activity.resources.displayMetrics.density

        var appearance by mutableStateOf(AppearanceSettings(themeMode = AppearanceThemeMode.LIGHT))
        var resolvedDark by mutableStateOf<Boolean?>(null)
        var pageDensity by mutableStateOf(0f)
        var dialogDensity by mutableStateOf(0f)
        var mountCount = 0
        var latestDraft = ""

        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)

        fun settle() {
            repeat(6) {
                Snapshot.sendApplyNotifications()
                looper.idleFor(Duration.ofMillis(16))
                frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                forceLayoutTree(activity.window.decorView)
                measureAndLayoutActivity(activity)
                looper.idle()
            }
        }

        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(
                    appearance = appearance,
                    provideGlassHost = true,
                    onResolvedDarkModeChange = { resolvedDark = it },
                ) {
                    var draftText by rememberSaveable { mutableStateOf("initial-draft") }
                    var counter by remember { mutableIntStateOf(1) }
                    LaunchedEffect(Unit) {
                        mountCount += 1
                        draftText = "edited-draft-$counter"
                    }
                    latestDraft = draftText
                    pageDensity = LocalDensity.current.density
                    Box(Modifier.size(100.dp))
                    Dialog(onDismissRequest = {}) {
                        dialogDensity = LocalDensity.current.density
                        Box(Modifier.size(40.dp))
                    }
                }
            }
            activity.setContentView(view)
            settle()

            assertEquals(false, resolvedDark)
            assertEquals(1, mountCount)
            assertEquals("edited-draft-1", latestDraft)
            assertEquals(baseDensity, pageDensity, 0.001f)
            assertEquals(baseDensity, dialogDensity, 0.001f)

            appearance = appearance.copy(themeMode = AppearanceThemeMode.DARK)
            settle()

            assertEquals(true, resolvedDark)
            assertEquals(1, mountCount)
            assertEquals("edited-draft-1", latestDraft)
            assertEquals(baseDensity, pageDensity, 0.001f)
            assertEquals(baseDensity, activity.resources.displayMetrics.density, 0.001f)

            appearance = appearance.copy(densityScale = 0.9f)
            settle()

            assertEquals(1, mountCount)
            assertEquals("edited-draft-1", latestDraft)
            assertEquals(baseDensity * 0.9f, pageDensity, 0.001f)
            assertEquals(baseDensity, activity.resources.displayMetrics.density, 0.001f)
            assertEquals(0.8f, normalizeAppearanceDensityScale(0.5f), 0.001f)
            assertEquals(1.1f, normalizeAppearanceDensityScale(1.5f), 0.001f)
            assertEquals(1f, normalizeAppearanceDensityScale(Float.NaN), 0.001f)
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun predictionCanBeAcceptedBySpaceOrContextMenuAndReturnsWhenCleared() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val suggestion = "请展开讲讲。"
        val spaceHint = activity.getString(R.string.input_prediction_space_hint)
        var width by mutableIntStateOf(320)
        var expanded by mutableStateOf(false)
        var prediction by mutableStateOf<String?>(null)
        var target: String? = null
        val callbacks = ComposerCallbacks(onPredictionTargetChanged = { target = it })
        var submits = 0
        lateinit var connection: InputConnection
        val menu = object : TextContextMenuProvider, TextContextMenuSession {
            var items = emptyList<TextContextMenuItem>()
            override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
                items = dataProvider.data().components.filterIsInstance<TextContextMenuItem>()
                awaitCancellation()
            }
            override fun close() {
                items = emptyList()
            }
        }
        fun settle() {
            Snapshot.sendApplyNotifications()
            looper.idleFor(Duration.ofMillis(200))
            measureAndLayoutActivity(activity)
            looper.idle()
        }
        fun nodes() = collectSemanticsNodes(activity.window.decorView)
        fun fieldNode() = nodes().single { it.config.contains(SemanticsActions.SetText) }
        fun field() = fieldNode().config
        fun predictionNode() = nodes().singleOrNull { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "$prediction $spaceHint" } == true
        }
        fun predictionLayout(): TextLayoutResult {
            val results = mutableListOf<TextLayoutResult>()
            val getLayout = checkNotNull(predictionNode()).config[SemanticsActions.GetTextLayoutResult]
            assertTrue(getLayout.action!!.invoke(results))
            return results.single()
        }
        fun longPress() {
            val host = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AbstractComposeView
            val root = host.getChildAt(0)
            val center = fieldNode().boundsInRoot.center
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(
                    down, SystemClock.uptimeMillis(), action, 1,
                    arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }),
                    arrayOf(MotionEvent.PointerCoords().apply { x = center.x; y = center.y; pressure = 1f }),
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
                )
                assertTrue(root.dispatchTouchEvent(event))
                event.recycle()
            }
            touch(MotionEvent.ACTION_DOWN)
            looper.idle()
            // Compose 的长按检测使用单调时钟，只推进 Robolectric 的主循环无法触发超时。
            Thread.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
            looper.idle()
            looper.idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 100L))
            touch(MotionEvent.ACTION_MOVE)
            settle()
            touch(MotionEvent.ACTION_UP)
            settle()
        }
        fun checkEditor(text: String, hint: Boolean, settleSteps: Int = 1) {
            repeat(settleSteps) { settle() }
            assertEquals(text, field()[SemanticsProperties.EditableText].text)
            assertEquals(hint, predictionNode() != null)
            assertEquals(if (text.isEmpty()) "chat" else null, target)
        }
        fun clear() {
            assertTrue(field()[SemanticsActions.SetText].action!!.invoke(AnnotatedString("")))
            checkEditor("", hint = true)
        }
        try {
            activity.setContent {
                AgentAppTheme(appearance = AppearanceSettings()) {
                    InterceptPlatformTextInput(interceptor = { request, _ ->
                        connection = request.createInputConnection(EditorInfo())
                        awaitCancellation()
                    }) {
                        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
                            AgentChatInputBar(
                                conversationKey = "chat", input = "", isCompacting = false, isStreaming = false,
                                expanded = expanded, onExpandedChange = { expanded = it },
                                contextUsage = AgentContextUsageUi(null, null), showContextUsage = false,
                                reasoningEffort = ReasoningEffort.OFF, availableReasoningEfforts = emptyList(),
                                pendingImages = emptyList(), pendingFileReferences = emptyList(),
                                isEditingMessage = false, editHasLaterTurns = false, preserveFollowingMessages = false,
                                onReasoningEffortChange = {}, onCompactContext = {}, canCompactContext = false,
                                onSubmit = { submits++ }, onStop = {}, onAttachImage = {}, onRemoveImage = {},
                                onAttachFiles = {}, onAttachFolder = {}, onAttachFilePath = {},
                                onRemoveFileReference = {}, onCancelMessageEdit = {},
                                composerCallbacks = callbacks, inputPrediction = prediction,
                                modifier = Modifier.width(width.dp),
                            )
                        }
                    }
                }
            }
            settle()
            controller.windowFocusChanged(true)
            assertTrue(field()[SemanticsActions.RequestFocus].action!!.invoke())
            checkEditor("", hint = false)
            connection.beginBatchEdit()
            connection.commitText(" ", 1)
            prediction = suggestion
            checkEditor("", hint = true)
            connection.endBatchEdit()
            checkEditor(" ", hint = false)
            clear()
            assertTrue(predictionLayout().placeholderRects.single() != null)
            longPress()
            val acceptLabel = activity.getString(R.string.input_prediction_accept)
            assertTrue("长按空输入框后出现的菜单项 ${menu.items}", menu.items.any { it.label == acceptLabel })
            with(menu.items.single { it.label == acceptLabel }) { menu.onClick() }
            checkEditor(suggestion, hint = false)
            assertEquals(TextRange(suggestion.length), field()[SemanticsProperties.TextSelectionRange])
            assertTrue(field()[SemanticsActions.SetSelection].action!!.invoke(0, suggestion.length, false))
            settle()
            assertTrue(menu.items.isNotEmpty() && menu.items.none { it.label == acceptLabel })
            clear()
            connection.commitText(" ", 1)
            checkEditor(suggestion, hint = false)
            assertEquals(TextRange(suggestion.length), field()[SemanticsProperties.TextSelectionRange])
            clear()
            connection.setComposingText("ni", 1)
            checkEditor("ni", hint = false)
            connection.commitText("你", 1)
            checkEditor("你", hint = false)
            clear()
            connection.setComposingText(" ", 1)
            checkEditor(" ", hint = false)
            connection.commitText("中", 1)
            checkEditor("中", hint = false)
            clear()
            connection.beginBatchEdit()
            connection.commitText("你", 1)
            connection.commitText(" ", 1)
            connection.endBatchEdit()
            checkEditor("你 ", hint = false)
            clear()
            connection.beginBatchEdit()
            connection.commitText(" ", 1, null)
            connection.endBatchEdit()
            connection.commitText("我", 1)
            checkEditor(suggestion + "我", hint = false)
            clear()
            activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", " "))
            assertTrue(field()[SemanticsActions.PasteText].action!!.invoke())
            checkEditor(" ", hint = false)
            clear()
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE))
            checkEditor(suggestion, hint = false)
            clear()
            val longSuggestion = "请列出每项修改的原因和影响。".repeat(15)
            width = 232
            prediction = longSuggestion
            checkEditor("", hint = true)
            val layout = predictionLayout()
            assertEquals(10, layout.lineCount)
            assertTrue(layout.layoutInput.text.text.endsWith("… $spaceHint"))
            assertTrue(layout.placeholderRects.single() != null)
            expanded = true
            checkEditor("", hint = true, settleSteps = 3)
            assertEquals("$longSuggestion $spaceHint", predictionLayout().layoutInput.text.text)
            expanded = false
            width = 128
            checkEditor("", hint = true, settleSteps = 3)
            val narrow = predictionLayout()
            val badge = checkNotNull(narrow.placeholderRects.single())
            assertTrue(badge.right <= narrow.size.width && badge.bottom <= narrow.size.height)
            connection.commitText(" ", 1)
            checkEditor(longSuggestion, hint = false)
            assertEquals(TextRange(longSuggestion.length), field()[SemanticsProperties.TextSelectionRange])
            assertEquals(0, submits)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun inputFadesOnlyOnEdgesWithMoreContent() = withComposerView { _, view, advanceFrames ->
        lateinit var scroll: ScrollState
        var contentHeight by mutableIntStateOf(80)
        view.setContent {
            scroll = rememberScrollState()
            Box {
                Box(Modifier.size(80.dp).composerScrollFade(scroll).verticalScroll(scroll)) {
                    Box(Modifier.size(80.dp, contentHeight.dp).background(Color.Black))
                }
            }
        }
        fun checkEdges(top: Boolean, bottom: Boolean) {
            advanceFrames(6)
            val size = scroll.viewportSize
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            fun alpha(y: Int) = android.graphics.Color.alpha(bitmap.getPixel(size / 2, y))
            assertEquals(255, alpha(size / 2))
            assertEquals(top, alpha(0) < 128)
            assertEquals(bottom, alpha(size - 1) < 128)
            if (top) assertTrue(alpha(size / 10) in (alpha(0) + 1)..254)
            if (bottom) assertTrue(alpha(size - 1 - size / 10) in (alpha(size - 1) + 1)..254)
            bitmap.recycle()
        }
        checkEdges(top = false, bottom = false)
        contentHeight = 240
        checkEdges(top = false, bottom = true)
        scroll.dispatchRawDelta(scroll.maxValue / 2f)
        checkEdges(top = true, bottom = true)
        scroll.dispatchRawDelta(scroll.maxValue.toFloat())
        checkEdges(top = true, bottom = false)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun chatInputExpandsBelowTopBarAndKeepsSelectionAndActionsInPlace() = withComposerView { activity, view, advanceFrames ->
        fun settle() = advanceFrames(8)
        val density = activity.resources.displayMetrics.density
        val conversationKey = "expanded-input"
        val topInset = 72.dp
        var appearance by mutableStateOf(AppearanceSettings())
        val lines = (1..15).map { "第 $it 行，测试输入区域。" }
        val draft = lines.joinToString("\n")
        var height by mutableIntStateOf(740)
        var width by mutableIntStateOf(360)
        var state by mutableStateOf(
            AgentChatHomeUiState(
                messages = listOf(AgentMessageUi("reply", "回复", usage = TokenUsageUi(contextTokens = 128))),
                input = "", isStreaming = false, thinkingEnabled = true,
                reasoningEffort = ReasoningEffort.MEDIUM,
                availableReasoningEfforts = listOf(ReasoningEffort.OFF, ReasoningEffort.MEDIUM),
            ),
        )
        val submitted = mutableListOf<String>()
        fun field() = collectSemanticsNodes(activity.window.decorView).single {
            it.config.contains(SemanticsActions.SetText)
        }
        // 正文上方还有容器的 8 dp 和编辑区的 5 dp 内边距，需检查外框上沿。
        fun inputTopDp() = field().boundsInRoot.top / density - 8f - 5f
        fun button(label: Int) = collectSemanticsNodes(activity.window.decorView, merged = true).single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(activity.getString(label)) == true
        }
        fun click(label: Int, frames: Int = 8) {
            assertTrue(button(label).config[SemanticsActions.OnClick].action!!.invoke())
            advanceFrames(frames)
        }
        fun type(text: String) {
            assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text)))
            settle()
        }
        try {
            view.setContent {
                AgentAppTheme(appearance = appearance, provideGlassHost = true) {
                    CompositionLocalProvider(LocalGlassPageBackdrop provides rememberGlassBackdrop()) {
                        HomeChatTheme {
                            AgentHomeScreen(
                                state = state, modelPickerState = AgentModelPickerUiState(),
                                conversationKey = conversationKey, topInset = topInset,
                                modifier = Modifier.size(width.dp, height.dp),
                                onAction = { if (it is AgentHomeAction.SubmitMessage) submitted += it.text },
                            )
                        }
                    }
                }
            }
            settle()
            assertTrue(field().config[SemanticsActions.RequestFocus].action!!.invoke())
            type(lines.take(9).joinToString("\n"))
            val nineLines = field().boundsInRoot.height
            type(lines.take(10).joinToString("\n"))
            val tenLines = field().boundsInRoot.height
            assertTrue(tenLines > nineLines)
            type(draft)
            assertEquals(tenLines, field().boundsInRoot.height, 1f)
            assertTrue(field().config[SemanticsActions.SetSelection].action!!.invoke(4, 9, false))
            settle()

            val send = button(R.string.chat_send).boundsInRoot
            val expand = button(R.string.chat_expand_input).boundsInRoot
            click(R.string.chat_expand_input, frames = 3)
            val opening = field().boundsInRoot
            assertEquals(send, button(R.string.chat_send).boundsInRoot)
            assertEquals(expand, button(R.string.chat_minimize_input).boundsInRoot)
            settle()
            val enlarged = field().boundsInRoot
            assertTrue(opening.height > tenLines && opening.height < enlarged.height)
            assertEquals((topInset + BarBackdropOverhang).value, inputTopDp(), 0.1f)
            assertEquals(expand, button(R.string.chat_minimize_input).boundsInRoot)
            assertEquals(send, button(R.string.chat_send).boundsInRoot)
            assertEquals(TextRange(4, 9), field().config[SemanticsProperties.TextSelectionRange])
            assertTrue(field().config[SemanticsProperties.Focused])
            click(R.string.chat_minimize_input, frames = 3)
            val closing = field().boundsInRoot
            assertTrue(closing.height < enlarged.height && closing.height > tenLines)
            assertEquals(send, button(R.string.chat_send).boundsInRoot)
            settle()
            assertEquals(tenLines, field().boundsInRoot.height, 1f)
            assertEquals(draft, field().config[SemanticsProperties.EditableText].text)
            assertEquals(TextRange(4, 9), field().config[SemanticsProperties.TextSelectionRange])

            click(R.string.chat_expand_input)
            height = 420
            settle()
            assertEquals(enlarged.top, field().boundsInRoot.top, 1f)
            assertEquals(send.top - 320 * density, button(R.string.chat_send).boundsInRoot.top, 1f)
            val emptyPopup = ComposerPopupUiState(status = ComposerPopupStatus.EMPTY, triggerKind = ComposerTriggerKind.AT)
            state = state.copy(composerState = ComposerUiState(popup = emptyPopup))
            settle()
            val popup = collectSemanticsNodes(activity.window.decorView).single { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "没有匹配的上下文引用" } == true
            }
            assertTrue(popup.boundsInRoot.height > 0f && popup.boundsInRoot.bottom < field().boundsInRoot.top)

            state = state.copy(composerState = ComposerUiState(), isStreaming = true)
            width = 320
            settle()
            val stop = button(R.string.chat_stop).boundsInRoot
            assertTrue(stop.right <= button(R.string.chat_send).boundsInRoot.left)
            assertEquals(send.width, button(R.string.chat_send).boundsInRoot.width, 1f)
            state = state.copy(isStreaming = false)
            settle()
            click(R.string.chat_send, frames = 3)
            assertEquals(listOf(draft), submitted)
            assertEquals("", field().config[SemanticsProperties.EditableText].text)
            val sending = field().boundsInRoot.height
            settle()
            assertTrue(sending > field().boundsInRoot.height && sending < tenLines)
            assertTrue(field().boundsInRoot.height < nineLines)
            val empty = field().boundsInRoot.height
            val shortWindowHeight = field().boundsInRoot.bottom - enlarged.top

            click(R.string.chat_expand_input, frames = 3)
            val interrupted = field().boundsInRoot.height
            assertTrue(interrupted > empty && interrupted < shortWindowHeight)
            click(R.string.chat_minimize_input, frames = 1)
            val reversing = field().boundsInRoot.height
            assertTrue(reversing > empty && reversing < shortWindowHeight)
            advanceFrames(2)
            assertTrue(field().boundsInRoot.height < reversing)
            settle()
            assertEquals(empty, field().boundsInRoot.height, 1f)

            click(R.string.chat_expand_input)
            assertEquals(enlarged.top, field().boundsInRoot.top, 1f)
            type(draft)
            click(R.string.chat_minimize_input)
            assertEquals(tenLines, field().boundsInRoot.height, 1f)
            click(R.string.chat_expand_input)
            type("短句")
            click(R.string.chat_minimize_input, frames = 3)
            val shortened = field().boundsInRoot.height
            settle()
            assertTrue(shortened > empty && shortened < tenLines)
            assertEquals(empty, field().boundsInRoot.height, 1f)

            appearance = appearance.copy(progressiveBlurEnabled = false)
            settle()
            click(R.string.chat_expand_input)
            assertEquals((topInset + 12.dp).value, inputTopDp(), 0.1f)
        } finally {
            BrowserSessionRegistry.requestRemove(conversationKey)
        }
    }

    // 独立推进每个用例的帧时钟，避免布局和动画依赖前一个用例的窗口状态。
    private fun withComposerView(block: (ComponentActivity, ComposeView, (Int) -> Unit) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            activity.setContentView(view)
            controller.windowFocusChanged(true)
            block(activity, view) { frames ->
                repeat(frames) {
                    Snapshot.sendApplyNotifications()
                    looper.idleFor(Duration.ofMillis(50))
                    clock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                    forceLayoutTree(activity.window.decorView)
                    measureAndLayoutActivity(activity)
                    looper.idle()
                }
            }
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h860dp-xxhdpi")
    fun predictionModelSelectionPreservesThePreferredEffort() = runBlocking {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val frameClock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
        val recomposer = Recomposer(scope.coroutineContext)
        val limited = Model(
            id = "limited", modelId = "limited", displayName = "Limited",
            reasoningCapabilities = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.MEDIUM)),
        )
        val full = Model(
            id = "full", modelId = "full", displayName = "Full",
            reasoningCapabilities = ModelReasoningCapabilities(supportedEfforts = listOf(ReasoningEffort.HIGH)),
        )
        val initial = InputPredictionSettings(reasoningEffort = ReasoningEffort.HIGH.wireValue)
        val original = RuntimeConfigRepository.inputPredictionSettingsFlow().first()
        val provider = ProviderRepository.addProvider(
            OpenAiCompatibleProviderSetting(
                id = "prediction-picker", name = "Test", baseUrl = "https://example.invalid/v1", apiKey = "test",
                models = listOf(limited, full),
            ),
        )
        val picker = AgentModelPickerProjector.project(listOf(provider), provider.id, limited.id)
        fun awaitScreen(condition: () -> Boolean) {
            repeat(60) {
                Snapshot.sendApplyNotifications()
                looper.idleFor(Duration.ofMillis(50))
                frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
                forceLayoutTree(activity.window.decorView)
                measureAndLayoutActivity(activity)
                looper.idle()
                if (condition()) return
            }
            error("预测设置页未更新")
        }
        fun option(label: String) = collectSemanticsNodes(activity.window.decorView, merged = true).firstOrNull { node ->
            node.config.contains(SemanticsActions.OnClick) &&
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }
        fun press(label: String) {
            val node = checkNotNull(option(label)) { label }
            assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
        }
        val follow = activity.getString(R.string.conversation_title_settings_follow_conversation)
        suspend fun select(label: String, expectedId: String?, displayedEffort: ReasoningEffort) {
            press(activity.getString(R.string.input_prediction_model))
            awaitScreen { option(label) != null }
            press(label)
            awaitScreen { option(follow) == null }
            val saved = RuntimeConfigRepository.inputPredictionSettingsFlow().first()
            assertEquals(initial.copy(modelId = expectedId), saved)
            awaitScreen { option(displayedEffort.displayName) != null }
        }
        try {
            RuntimeConfigRepository.setInputPredictionSettings(initial)
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val view = ComposeView(activity)
            view.setParentCompositionContext(recomposer)
            view.setContent {
                AgentAppTheme(appearance = AppearanceSettings(), provideGlassHost = true) {
                    InputPredictionSettingsScreen(pickerState = picker, onBack = {})
                }
            }
            activity.setContentView(view)
            awaitScreen { option(ReasoningEffort.MEDIUM.displayName) != null }
            select(follow, null, ReasoningEffort.MEDIUM)
            select(limited.displayName, limited.id, ReasoningEffort.MEDIUM)
            select(full.displayName, full.id, ReasoningEffort.HIGH)
        } finally {
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
            RuntimeConfigRepository.setInputPredictionSettings(original)
            ProviderRepository.deleteProvider(provider.id)
        }
    }

    @Test
    fun primaryAndSecondaryScreensComposeAndInteract() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val looper = shadowOf(Looper.getMainLooper())
        val appInfo = activity.application.applicationInfo
        val previousLocaleConfig = ReflectionHelpers.getField<Int>(appInfo, "localeConfigRes")

        var screenIndex by mutableIntStateOf(0)
        var backPressedCount = 0
        val baseDensity = activity.resources.displayMetrics.density
        var pageDensity = 0f

        val toolsState = AgentToolsUiState(
            groups = listOf(
                ToolGroupUi(
                    id = "device",
                    title = "设备控制",
                    tools = listOf(
                        ToolItemUi(id = "terminal", title = "终端", summary = "执行命令"),
                    ),
                ),
            ),
        )
        val skillsState = AgentSkillsUiState(
            isLoading = false,
            skills = listOf(
                SkillItemUi(
                    id = "demo-skill",
                    name = "Demo Skill",
                    description = "测试技能描述",
                    source = "builtin",
                    installed = true,
                    enabled = true,
                    capabilities = emptyList(),
                ),
            ),
        )
        val permissionsState = PermissionHealthUiState(
            items = listOf(
                PermissionHealthItemUi(
                    id = "overlay",
                    title = "悬浮窗权限",
                    summary = "用于显示运行胶囊",
                    status = PermissionStatusUi.Available,
                    primaryActionLabel = "已授权",
                ),
            ),
        )
        val memoryState = AgentMemoryUiState(
            isLoading = false,
            enabled = true,
            savedContent = "# Memory",
            draft = "# Memory",
        )
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val characterStore = CharacterLibraryStore(activity, storeScope)
        val catalogStore = CommunityCatalogStore(activity, storeScope)
        val browserSession = BrowserSessionRegistry.get("test-session")

        try {
            // Robolectric 的 ApplicationInfo 未载入 Manifest 引用的语言资源。
            ReflectionHelpers.setField(appInfo, "localeConfigRes", R.xml.locales_config)
            activity.setContent {
                key(screenIndex) {
                    AgentAppTheme(appearance = AppearanceSettings()) {
                        pageDensity = LocalDensity.current.density
                        when (screenIndex) {
                            0 -> AppearanceSettingsScreen(onBack = { backPressedCount++ })
                            1 -> SettingsScreen(context = activity, onNavigate = {}, onBack = { backPressedCount++ })
                            2 -> ModelProviderListScreen(onNavigate = {}, onBack = { backPressedCount++ })
                            3 -> ModelProviderDetailScreen(
                                newType = NewProviderType.OpenAiCompatible,
                                onBack = { backPressedCount++ },
                            )
                            4 -> AgentToolsScreen(state = toolsState, onAction = {})
                            5 -> WebToolsSettingsScreen(onBack = { backPressedCount++ })
                            6 -> AgentSkillsScreen(state = skillsState, onAction = {})
                            7 -> SubagentSettingsScreen(onBack = { backPressedCount++ })
                            8 -> McpServersScreen(onNavigate = {}, onBack = { backPressedCount++ })
                            9 -> PermissionHealthScreen(state = permissionsState, onAction = {})
                            10 -> SystemEnhanceScreen(onAction = {})
                            11 -> DataBackupScreen(
                                context = activity,
                                onBack = { backPressedCount++ },
                                onExport = { error("unused") },
                                onImport = { error("unused") },
                            )
                            12 -> AgentMemoryScreen(state = memoryState, onAction = {})
                            13 -> SpeechSettingsScreen(onBack = { backPressedCount++ }, onNavigate = {})
                            14 -> SpeechRecognitionScreen(onBack = { backPressedCount++ }, onOpenOss = {})
                            15 -> SpeechSynthesisScreen(onBack = { backPressedCount++ })
                            16 -> SpeechOssScreen(onBack = { backPressedCount++ })
                            17 -> CommunityCatalogScreen(store = catalogStore, onNavigate = {}, onBack = { backPressedCount++ })
                            18 -> CharacterLibraryScreen(store = characterStore, onNavigate = {}, onBack = { backPressedCount++ })
                            19 -> CharacterPersonaScreen(store = characterStore, onBack = { backPressedCount++ })
                            20 -> CharacterMemoryScreen(id = "char-1", store = characterStore, onBack = { backPressedCount++ })
                            21 -> LinuxEnvironmentScreen(context = activity, onNavigate = {}, onBack = { backPressedCount++ })
                            22 -> LinuxFilesScreen(context = activity, distribution = "alpine", onBack = { backPressedCount++ })
                            23 -> SharedFoldersScreen(context = activity, onBack = { backPressedCount++ })
                            24 -> WorkspaceScreen(onBack = { backPressedCount++ })
                            25 -> AgentBrowserScreen(session = browserSession, onBack = { backPressedCount++ })
                            26 -> AgentResultCard(
                                state = AgentOverlayState(
                                    phase = AgentOverlayPhase.FINISHED,
                                    status = AgentOverlayStatus.ResultReady,
                                    detailText = "Task completed",
                                ),
                                onClose = {},
                                onOpenEta = {},
                            )
                            27 -> AgentAppRoot()
                            28 -> ConversationTitleSettingsScreen(onBack = { backPressedCount++ })
                            29 -> AssistantOverlaySettingsScreen(onBack = { backPressedCount++ })
                            30 -> InputPredictionSettingsScreen(AgentModelPickerUiState(), onBack = { backPressedCount++ })
                        }
                    }
                }
            }

            for (index in 0..30) {
                screenIndex = index
                looper.idle()
                measureAndLayoutActivity(activity)
                looper.idle()
                assertEquals(baseDensity, pageDensity, 0.001f)
                val nodes = collectSemanticsNodes(activity.window.decorView)
                assertTrue(
                    "Expected non-empty semantics tree for screenIndex=$index",
                    nodes.isNotEmpty(),
                )
            }

            // 验证 AppearanceSettingsScreen 返回按钮语义点击可触发 onBack
            screenIndex = 0
            looper.idle()
            measureAndLayoutActivity(activity)
            looper.idle()
            val backLabel = activity.getString(R.string.action_back)
            val backButtons = collectSemanticsNodes(activity.window.decorView, merged = true).filter { node ->
                node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == backLabel } == true
            }
            assertTrue(backButtons.isNotEmpty())
            val clicked = backButtons.first().config[SemanticsActions.OnClick].action?.invoke()
            assertEquals(true, clicked)
            assertEquals(1, backPressedCount)
        } finally {
            controller.pause().stop().destroy()
            ReflectionHelpers.setField(appInfo, "localeConfigRes", previousLocaleConfig)
        }
    }

    private fun forceLayoutTree(view: View) {
        view.forceLayout()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) forceLayoutTree(view.getChildAt(index))
        }
    }

    private fun measureAndLayoutActivity(activity: ComponentActivity) {
        val decor = activity.window.decorView
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
        decor.measure(widthSpec, heightSpec)
        decor.layout(0, 0, 1080, 2400)
    }

    private fun collectSemanticsNodes(root: View, merged: Boolean = false): List<SemanticsNode> {
        val result = mutableListOf<SemanticsNode>()
        fun visitView(view: View) {
            if (view is AbstractComposeView) {
                val child = view.getChildAt(0)
                if (child != null) {
                    runCatching {
                        val ownerField = child.javaClass.getMethod("getSemanticsOwner")
                        val semanticsOwner = ownerField.invoke(child)
                        val rootMethod = if (merged) "getRootSemanticsNode" else "getUnmergedRootSemanticsNode"
                        val rootNode = semanticsOwner.javaClass
                            .getMethod(rootMethod)
                            .invoke(semanticsOwner) as SemanticsNode
                        fun collect(node: SemanticsNode) {
                            result.add(node)
                            node.children.forEach(::collect)
                        }
                        collect(rootNode)
                    }
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    visitView(view.getChildAt(i))
                }
            }
        }
        visitView(root)
        return result
    }
}
