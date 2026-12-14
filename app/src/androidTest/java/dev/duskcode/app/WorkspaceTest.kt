package dev.duskcode.app

import androidx.compose.ui.test.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun label(id: Int, vararg args: Any) = ui.activity.getString(id, *args)

    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(10000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(label: String) {
        waitFor(hasContentDescription(label))
        ui.onNodeWithContentDescription(label).performClick()
    }

    private fun newChat() {
        ui.onNodeWithContentDescription("Создать чат").assertDoesNotExist()
        tap(label(R.string.chat_list))
        ui.onNodeWithTag("newChat").performClick()
        waitFor(hasText(label(R.string.new_chat)) and hasTestTag("chatMenu"))
    }

    @Test fun offlineRequestOpensConnectionPanel() {
        newChat()
        ui.onNodeWithContentDescription(label(R.string.send)).assertIsNotEnabled()
        ui.onNodeWithTag("draft").performTextInput("Привет")
        ui.onNodeWithContentDescription(label(R.string.send)).assertIsEnabled().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor(hasText(label(R.string.model_id)))
        ui.onNodeWithTag("detail").assertDoesNotExist()
    }

    @Test fun modelEffortAndUsage() {
        newChat()
        ui.onNodeWithText(label(R.string.connect)).assertExists()
        ui.onNodeWithText("Medium").performClick()
        ui.onNodeWithText("Xhigh").performClick()
        waitFor(hasText("Xhigh"))
        ui.onNodeWithTag("draft").performTextInput("Hello")
        tap(label(R.string.context))
        ui.onNodeWithText(label(R.string.system_instruction)).assertIsDisplayed()
        ui.onNodeWithText(label(R.string.tools)).assertIsDisplayed()
        ui.onNodeWithText(label(R.string.draft)).assertIsDisplayed()
        waitFor(hasText("1"))
        val bar = ui.onNodeWithTag("usageBar").captureToImage()
        assertTrue(bar.width > bar.height)
        val pixels = bar.toPixelMap()
        val colors = (0 until pixels.width).map { pixels[it, pixels.height / 2].toArgb() }
        assertTrue("System segment must be visible", Amber.toArgb() in colors)
    }

    @Test fun chatPermissionsRequireConfiguredTools() {
        newChat()
        ui.onNodeWithTag("chatMenu").performClick()
        ui.onNodeWithText(label(R.string.permissions)).performClick()
        waitFor(hasText(label(R.string.setup_tools), substring = true))
        ui.onNodeWithText(label(R.string.bypass)).assertDoesNotExist()
    }

    @Test fun renameAndDelete() {
        newChat()
        ui.onNodeWithTag("chatMenu").performClick()
        ui.onNodeWithText(label(R.string.rename)).performClick()
        ui.onNode(hasSetTextAction() and hasText(label(R.string.title))).performTextReplacement("Черновой чат")
        ui.onNodeWithText(label(R.string.save)).performClick()
        waitFor(hasTestTag("chatMenu") and hasText("Черновой чат"))
        ui.onNodeWithTag("chatMenu").performClick()
        ui.onNodeWithText(label(R.string.delete)).performClick()
        ui.onNodeWithText(label(R.string.delete_chat)).performClick()
        ui.waitUntil(5000) {
            ui.onAllNodes(hasText("Черновой чат")).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun savedKeyIsBoundToEndpoint() = kotlinx.coroutines.runBlocking {
        val vault = dev.duskcode.app.credentials.ProviderVault(ui.activity.application, "duskcode.fixture")
        try {
            vault.save("https://one.test", "test-key")
            assertTrue(vault.restore("https://one.test") == "test-key")
            assertTrue(runCatching { vault.restore("https://two.test") }.isFailure)
        } finally { vault.clear() }
    }

    @Test fun terminalExecutesAndShowsExitCode() {
        tap(label(R.string.chat_list))
        ui.onNodeWithText(label(R.string.terminal)).performClick()
        ui.onNodeWithTag("command").performTextInput("printf hello; exit 7")
        ui.onNodeWithText(label(R.string.execute)).performClick()
        waitFor(hasText(label(R.string.exit_output, 7, "hello"), substring = true))
    }

    @Test fun changeLanguageAndRestore() {
        val original = AppLanguage.current(ui.activity)
        val english = label(R.string.new_chat) == "New chat"
        fun change(option: String, expected: String) {
            tap(label(R.string.chat_list))
            ui.onNodeWithText(label(R.string.settings)).performClick()
            ui.onNodeWithText(label(R.string.appearance)).performClick()
            ui.onNodeWithText(option).performClick()
            ui.onNodeWithText(label(R.string.save)).performScrollTo().performClick()
            waitFor(hasContentDescription(expected))
        }
        change(if (english) "Русский" else "English", if (english) "Список чатов" else "Chats")
        change(when (original) {
            "ru" -> "Русский"
            "en" -> "English"
            else -> label(R.string.system_language)
        }, if (english) "Chats" else "Список чатов")
        assertTrue(AppLanguage.current(ui.activity) == original)
    }

    @Test fun appearancePresets() {
        tap(label(R.string.chat_list))
        ui.onNodeWithText(label(R.string.settings)).performClick()
        ui.onNodeWithText(label(R.string.appearance)).performClick()
        ui.onNodeWithText("English").assertExists()
        ui.onNodeWithText("Русский").assertExists()
        ui.onNodeWithText(label(R.string.system_language)).assertExists()
        ui.onNodeWithText(label(R.string.large)).performClick()
        waitFor(hasText(label(R.string.chat_zoom, 125)))
        ui.onNodeWithText(label(R.string.medium)).performClick()
        waitFor(hasText(label(R.string.chat_zoom, 100)))
    }

    @Test fun drawerAnimatesAndSettingsOpen() {
        waitFor(hasContentDescription(label(R.string.chat_list)))
        ui.mainClock.autoAdvance = false
        try {
            tap(label(R.string.chat_list))
            ui.mainClock.advanceTimeBy(80)
            val midway = ui.onNodeWithContentDescription(label(R.string.close_menu)).fetchSemanticsNode().positionInRoot.x
            ui.mainClock.advanceTimeBy(1000)
            val end = ui.onNodeWithContentDescription(label(R.string.close_menu)).fetchSemanticsNode().positionInRoot.x
            assertTrue("drawer moves in from the left", midway < end)
        } finally {
            ui.mainClock.autoAdvance = true
        }
        ui.onNodeWithText(label(R.string.settings)).performClick()
        waitFor(hasText(label(R.string.provider_model)))
        ui.onNodeWithText(label(R.string.provider_model)).performClick()
        waitFor(hasText(label(R.string.custom_provider)))
        ui.onNodeWithText(label(R.string.custom_provider)).performClick()
        ui.onNodeWithText(label(R.string.model_id)).assertIsDisplayed()
    }
}
