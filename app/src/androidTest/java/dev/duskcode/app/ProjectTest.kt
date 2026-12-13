package dev.duskcode.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import dev.duskcode.app.terminal.*
import dev.duskcode.bridge.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
private suspend fun opened() = Bridge().execute(Request.Open(":memory:", app.applicationInfo.nativeLibraryDir))

class ProjectExecutionTest {
    @Test fun projectRoundTrip(): Unit = runBlocking {
        val shell = Terminal(app)
        val termux = InstrumentationRegistry.getArguments().getString("termux") == "true"
        val root = "dusk-check-${UUID.randomUUID()} 'test"
        assertFalse(validPath("../other"))
        assertFalse(validPath("a/../other"))
        assertFalse(validPath("/tmp"))
        shell.prepare(root, termux)
        try {
            val create = shell.execute("printf 'alpha\\nbeta\\n' > 'demo file.txt'; printf hidden > .env; pwd", termux, 10, root)
            assertTrue(create.output, create.output.trimEnd().endsWith(root))
            val created = create.report.changes!!
            assertEquals(created.toString(), 1, created.files.size)
            assertEquals("added", created.files.single().kind)
            assertEquals(2, created.files.single().added)
            val modify = shell.execute("printf 'alpha\\ngamma\\n' > 'demo file.txt'; printf fine; exit 7", termux, 10, root)
            assertEquals(7, modify.report.code)
            assertFalse(modify.output.contains("gamma"))
            val diff = modify.report.changes!!.files.single()
            assertTrue(diff.patch, diff.patch.contains("-beta\n+gamma"))
            assertEquals("modified", diff.kind)
            val remove = shell.execute("rm 'demo file.txt' .env", termux, 10, root)
            assertEquals("deleted", remove.report.changes!!.files.single().kind)
            assertEquals(125, shell.execute("printf wrong", termux, 10, "$root/missing").report.code)
        } finally {
            shell.execute("cd ${quotePath("./$root")} && rm -f 'demo file.txt' .env && cd .. && rmdir ${quotePath("./$root")}", termux, 10)
        }
    }

    @Test fun backgroundTurnUsesOriginalProject(): Unit = runBlocking {
        val root = "agent-${UUID.randomUUID()}"
        val console = Console(app, this)
        val initial = opened()
        val s = initial.copy(remote = true, active = 7, chats = listOf(Chat(7, "one", 1), Chat(8, "two", 2)),
            projects = listOf(Project(1, "one", root, false, ""), Project(2, "two", "other", true, "")),
            settings = initial.settings.copy(terminalTool = true, endpoint = "https://example.test"))
        console.prepare(root, false)
        try {
            val gate = CommandGate(console)
            gate.choose(s, CommandMode.Bypass)
            val running = s.copy(active = 8, generating = 7, command = Command(90, "pwd", s.settings.endpoint, false, 8, root, 1))
            assertNull(gate.update(running))
            withTimeout(15000) { while (console.busy) delay(10) }
            val output = gate.update(running)!!.output
            assertTrue(output, output.trimEnd().endsWith(root))
        } finally { Terminal(app).execute("rmdir $root", false, 5) }
    }

    @Test fun projectAndContextRoundTrip(): Unit = runBlocking {
        val bridge = Bridge()
        val s = opened()
        val project = Project(0, "Project", "my-project", false, "Prefer Kotlin")
        val saved = bridge.execute(Request.SaveProject(s.active, project))
        try {
            assertEquals("my-project", saved.root)
            assertTrue(saved.usage.project > 0)
            val policy = Policy(3, 75, "Current task")
            val configured = bridge.execute(Request.Context(s.active, policy))
            assertEquals(policy, configured.policy)
            val usage = bridge.estimate(s.active, "Hello")
            assertTrue(usage.note > 0)
            assertEquals(1, usage.draft)
            val detached = bridge.execute(Request.Attach(s.active, null))
            assertNull(detached.project)
            assertEquals(0, detached.usage.project)
        } finally {
            bridge.execute(Request.ForgetProject(saved.project!!.id))
            bridge.execute(Request.Context(s.active, s.policy))
        }
    }
}

class ActivityPanelTest {
    @get:Rule val ui = createComposeRule()

    @Test fun revealActionAndDiff() {
        val s = runBlocking { opened() }
        val change = runBlocking { Bridge().diff(Request.Diff(
            mapOf("src/app.kt" to "fun greet() = \"hello\"\n"),
            mapOf("src/app.kt" to "fun greet() = \"Hello!\"\n"), false)) }
        val step = ActivityStep("./gradlew test", true, "demo", "BUILD SUCCESSFUL", false, Report(1280, 0, change))
        val message = Message("user", "Test", "", null, 1, false, listOf(step))
        ui.setContent {
            val scope = rememberCoroutineScope()
            val console = remember { Console(app, scope) }
            DuskTheme {
                Surface(Modifier.width(360.dp).wrapContentHeight(), color = Sky) {
                    Column(Modifier.padding(12.dp)) { AgentActivity(message, s, console) }
                }
            }
        }
        ui.onNodeWithText(app.uiString(R.string.agent_actions, 1)).performClick()
        ui.onNodeWithText("src/app.kt").performClick()
        ui.onNodeWithText("+fun greet() = \"Hello!\"").assertIsDisplayed()
        ui.onNodeWithText("-fun greet() = \"hello\"").assertIsDisplayed()
        ui.onNodeWithText("./gradlew test", substring = true).performClick()
        ui.onNodeWithText("BUILD SUCCESSFUL").assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("preview") == "true") {
            val image = ui.onNodeWithTag("activity-1").captureToImage()
            app.cacheDir.resolve("activity.png").outputStream().use {
                image.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}
