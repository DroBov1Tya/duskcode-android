package dev.duskcode.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.test.platform.app.InstrumentationRegistry
import dev.duskcode.app.terminal.Console
import dev.duskcode.bridge.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TranscriptTest {
    @get:Rule val ui = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun snapshot() = runBlocking {
        Bridge().execute(Request.Open(":memory:", context.applicationInfo.nativeLibraryDir))
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(6000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun everyPinchReflowsTextBeforeLift() {
        var saved by mutableIntStateOf(100)
        ui.setContent {
            DuskTheme {
                ZoomChat(saved, Modifier.fillMaxSize(), { saved = it }) {
                    Text("Zoom", Modifier.testTag("sizeProbe"), fontSize = 24.sp)
                }
            }
        }
        val area = ui.onNodeWithTag("zoomArea")
        fun height() = ui.onNodeWithTag("sizeProbe").fetchSemanticsNode().size.height
        fun begin() = area.performTouchInput {
            down(0, center - Offset(100f, 0f))
            down(1, center + Offset(100f, 0f))
        }
        fun spread(radius: Float) = area.performTouchInput {
            updatePointerTo(0, center - Offset(radius, 0f))
            updatePointerTo(1, center + Offset(radius, 0f))
            move()
        }
        fun release() = area.performTouchInput { up(1); up(0) }
        val start = height()
        begin()
        spread(140f)
        ui.onNodeWithTag("zoom").assertTextEquals("140%")
        val large = height()
        assertTrue(large > start)
        assertEquals(100, saved)
        release()
        ui.waitForIdle()
        assertEquals(140, saved)
        begin()
        spread(80f)
        ui.onNodeWithTag("zoom").assertTextEquals("112%")
        val middle = height()
        assertTrue(middle in (start + 1) until large)
        spread(50f)
        ui.onNodeWithTag("zoom").assertTextEquals("70%")
        assertTrue(height() < start)
        assertEquals(140, saved)
        release()
        ui.waitForIdle()
        assertEquals(70, saved)
        begin()
        spread(320f)
        ui.onNodeWithTag("zoom").assertTextEquals("200%")
        assertTrue(height() > large)
        release()
    }

    @Test fun streamedBoldAndLiteralCode() {
        val settings = snapshot().settings
        var raw by mutableStateOf("Адрес: **192.")
        ui.setContent {
            DuskTheme {
                val scope = rememberCoroutineScope()
                val console = remember { Console(context, scope) }
                Surface(color = Sky) { ResponseText(raw, settings, console, streaming = true) }
            }
        }
        ui.runOnIdle { raw = "Адрес: **192.0.2.1** (через `curl`).\n\n```sh\nprintf '**raw**'\n```" }
        val address = "Адрес: 192.0.2.1 (через curl)."
        waitFor(hasText(address))
        val displayed = ui.onNodeWithText(address).fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertTrue(displayed.spanStyles.any {
            it.item.fontWeight == FontWeight.Bold && displayed.text.substring(it.start, it.end) == "192.0.2.1"
        })
        ui.onNodeWithText("printf '**raw**'").assertExists()
        ui.onNodeWithContentDescription(context.uiString(R.string.run_block)).assertDoesNotExist()
    }

    @Test fun formattedTranscriptAtPhoneWidth() {
        val source = """
            ## Проверка сервера

            Адрес **192.0.2.1** доступен. Время ответа — `42 мс`.

            - [x] Проверить соединение
            - [ ] Обновить конфигурацию

            | Проверка | Результат |
            | --- | --- |
            | HTTP | **200 OK** |
            | Задержка | 42 мс |

            > Повторить проверку можно в терминале.

            ```bash
            printf 'Ready\n'
            ```
        """.trimIndent()
        val s = snapshot().copy(messages = listOf(
            Message("user", "Покажи пример отчёта о проверке", "", null, 12, false),
            Message("assistant", source, "", 2800, 13, true),
        ))
        ui.setContent {
            DuskTheme {
                val vm = viewModel<ChatViewModel>()
                val list = rememberLazyListState()
                Surface(Modifier.width(360.dp).height(780.dp).testTag("preview"), color = Sky) {
                    Conversation(s, Modifier.fillMaxSize(), list, vm)
                }
            }
        }
        waitFor(hasText("200 OK"))
        ui.onNodeWithText("Проверка сервера").assertIsDisplayed()
        ui.onNodeWithContentDescription(context.uiString(R.string.unpin)).assertIsDisplayed()
        val image = ui.onNodeWithTag("preview").captureToImage()
        if (InstrumentationRegistry.getArguments().getString("preview") == "true") {
            context.cacheDir.resolve("transcript.png").outputStream().use {
                image.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        ui.onAllNodesWithContentDescription(context.uiString(R.string.fork))[1].performClick()
        ui.onNodeWithText(context.uiString(R.string.fork_hint)).assertIsDisplayed()
        ui.onNodeWithText(context.uiString(R.string.cancel)).performClick()
    }

    @Test fun manualShellBlockHasReviewAndLocalOutput() {
        val settings = snapshot().settings.copy(termux = false)
        lateinit var console: Console
        ui.setContent {
            DuskTheme {
                val scope = rememberCoroutineScope()
                console = remember { Console(context, scope) }
                ResponseText("```bash\nprintf test-shell\n```", settings, console)
            }
        }
        val run = context.uiString(R.string.run_block)
        waitFor(hasContentDescription(run))
        ui.onNodeWithContentDescription(run).performClick()
        ui.onNodeWithText(context.uiString(R.string.cancel)).performClick()
        ui.runOnIdle { assertTrue(console.history.isEmpty()) }
        ui.onNodeWithContentDescription(run).performClick()
        ui.onNodeWithText(context.uiString(R.string.run)).performClick()
        waitFor(hasText(context.uiString(R.string.exit_output, 0, "test-shell")))
        ui.runOnIdle { assertNull(console.reviewed) }
    }

    @Test fun findPinnedAndJumpToOriginalPosition() {
        val s = snapshot().copy(messages = listOf(
            Message("user", "first", "", null, 10, false),
            Message("assistant", "second", "", 100, 20, true),
            Message("user", "third", "", null, 30, false),
        ))
        var selected = -1
        ui.setContent { DuskTheme { Column { MessageIndex(s) { selected = it } } } }
        ui.onNodeWithText(context.uiString(R.string.pinned_count, 1)).performClick()
        ui.onNodeWithText("third").assertDoesNotExist()
        ui.onNodeWithText("second").performClick()
        assertEquals(1, selected)
        ui.onNodeWithText(context.uiString(R.string.prompts_only)).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("FIRST")
        ui.onNodeWithText("first").performClick()
        assertEquals(0, selected)
    }
}
