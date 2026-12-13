package dev.duskcode.app

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.duskcode.app.terminal.CommandGate
import dev.duskcode.app.terminal.CommandMode
import dev.duskcode.app.terminal.Console
import dev.duskcode.bridge.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

// Only the provider event is synthetic. Commands run in the actual Android shell.
private suspend fun configured(): Snapshot {
    val s = Bridge().execute(Request.Open(":memory:", context.applicationInfo.nativeLibraryDir))
    return s.copy(remote = true, settings = s.settings.copy(
        endpoint = "https://fixture.test/v1", remoteModel = "fixture", termux = false, terminalTool = true))
}

private fun Snapshot.pending(id: Long = 10, text: String = "printf ready; exit 7") =
    copy(generating = active, command = Command(id, text, settings.endpoint, false, 5))

private suspend fun Console.finish() = withTimeout(6000) { while (busy) delay(10) }

class CommandGateTest {
    @Test fun budgetPauseResumesWithoutReplayAndResetsNextTurn(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val setup = configured()
        val s = setup.copy(settings = setup.settings.copy(steps = 2))
        gate.choose(s, CommandMode.Bypass)
        fun at(id: Long, step: Long): Snapshot {
            val turn = s.pending(id, "printf step$id")
            return turn.copy(command = turn.command!!.copy(step = step))
        }
        val next = at(11, 3)
        repeat(4) { assertNull(gate.update(next)) }
        assertEquals(R.string.checkpoint, gate.pause)
        assertFalse(console.busy)
        gate.resume(next.command!!)
        gate.update(next)
        console.finish()
        assertEquals(11L, gate.update(next)!!.id)
        assertNull(gate.update(next))
        val fourth = at(12, 4)
        gate.update(fourth)
        console.finish()
        assertEquals(12L, gate.update(fourth)!!.id)
        gate.update(s)
        gate.update(at(20, 3))
        assertEquals(R.string.checkpoint, gate.pause)
        assertEquals(2, console.history.size)
    }

    @Test fun unlimitedStillPausesRepeatedFailures(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val setup = configured()
        val s = setup.copy(settings = setup.settings.copy(steps = 0))
        gate.choose(s, CommandMode.Bypass)
        for (i in 1L..4L) {
            val turn = s.pending(i, "exit 7")
            gate.update(turn)
            if (i == 4L) {
                assertEquals(R.string.repeat_pause, gate.pause)
                assertFalse(console.busy)
                gate.stop()
                assertNull(gate.update(turn))
            } else {
                console.finish()
                assertEquals(i, gate.update(turn)!!.id)
            }
        }
        assertEquals(3, console.history.size)
    }

    @Test fun twoHundredAndroidCommandsInOrder(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured()
        assertEquals(0, s.settings.steps)
        gate.choose(s, CommandMode.Bypass)
        for (i in 1L..200L) {
            val base = s.pending(i, "printf step$i")
            val turn = base.copy(command = base.command!!.copy(step = i))
            gate.update(turn)
            console.finish()
            assertEquals(Request.ToolResult(i, context.uiString(R.string.exit_output, 0, "step$i")), gate.update(turn))
        }
        assertEquals(20, console.history.size)
    }

    @Test fun manualByDefaultAndNoUpgradeDuringTurn(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured().pending()
        gate.choose(s, CommandMode.Bypass)
        assertNull(gate.update(s))
        assertTrue(gate.needsApproval(s.command!!))
        assertFalse(console.busy)
        assertTrue(console.history.isEmpty())
    }

    @Test fun runOnlyWaitsForOutputReview(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured()
        gate.choose(s, CommandMode.Run)
        val turn = s.pending()
        assertNull(gate.update(turn))
        assertFalse(gate.needsApproval(turn.command!!))
        console.finish()
        repeat(3) { assertNull(gate.update(turn)) }
        assertTrue(gate.needsApproval(turn.command!!))
        assertEquals(context.uiString(R.string.exit_output, 7, "ready"), console.history.single().output)
    }

    @Test fun bypassRunsAndReturnsEachStepOnce(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured()
        gate.choose(s, CommandMode.Bypass)
        for (id in 11L..12L) {
            val turn = s.pending(id, "printf step$id; exit 7")
            repeat(5) { assertNull(gate.update(turn)) }
            console.finish()
            assertEquals(Request.ToolResult(id, context.uiString(R.string.exit_output, 7, "step$id")), gate.update(turn))
            assertFalse(gate.needsApproval(turn.command!!))
            repeat(5) { assertNull(gate.update(turn)) }
        }
        assertEquals(2, console.history.size)
    }

    @Test fun revocationDuringExecutionPreventsSharing(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured()
        gate.choose(s, CommandMode.Bypass)
        val turn = s.pending()
        gate.update(turn)
        gate.revoke()
        console.finish()
        assertNull(gate.update(turn))
        assertTrue(gate.needsApproval(turn.command!!))
        assertEquals(1, console.history.size)
    }

    @Test fun cancellingACommandDoesNotRestartItOrCancelManualWork(): Unit = runBlocking {
        val console = Console(context, this)
        val gate = CommandGate(console)
        val s = configured()
        gate.choose(s, CommandMode.Bypass)
        val turn = s.pending()
        gate.update(turn)
        console.cancelTool()
        console.finish()
        repeat(3) { assertNull(gate.update(turn)) }
        assertFalse(console.busy)
        assertTrue(console.history.isEmpty())
        console.run("printf manual", false, 5)
        console.cancelTool()
        console.finish()
        assertEquals(context.uiString(R.string.exit_output, 0, "manual"), console.history.single().output)
    }

    @Test fun inconsistentRequestRequiresManualReview(): Unit = runBlocking {
        val console = Console(context, this)
        val s = configured()
        val turn = s.pending()
        for (change in listOf(
            turn.copy(command = turn.command!!.copy(server = "https://other.test")),
            turn.copy(command = turn.command!!.copy(termux = true)),
            turn.copy(settings = s.settings.copy(terminalTool = false)),
            turn.copy(settings = s.settings.copy(termux = true)),
            turn.copy(remote = false)
        )) {
            val gate = CommandGate(console)
            gate.choose(s, CommandMode.Bypass)
            assertNull(gate.update(change))
            assertTrue(gate.needsApproval(change.command!!))
            assertNull(gate.update(turn))
            assertFalse(console.busy)
        }
    }

    @Test fun permissionSurvivesChatsProvidersAndRecreation(): Unit = runBlocking {
        val store = context.getSharedPreferences("test.command.permissions", 0)
        val console = Console(context, this)
        val s = configured()
        try {
            store.edit().putString("command_mode", "unknown").commit()
            val gate = CommandGate(console, store)
            assertEquals(CommandMode.Ask, gate.mode)
            gate.choose(s, CommandMode.Bypass)
            val other = s.copy(active = s.active + 1)
            gate.update(other)
            gate.stop()
            gate.update(other)
            assertEquals(CommandMode.Bypass, gate.mode)
            val restored = CommandGate(console, store)
            val turn = other.copy(settings = s.settings.copy(remoteModel = "other",
                endpoint = "https://second.test/v1")).pending()
            assertNull(restored.update(turn))
            console.finish()
            assertEquals(Request.ToolResult(10, context.uiString(R.string.exit_output, 7, "ready")),
                restored.update(turn))
            restored.choose(other, CommandMode.Run)
            assertEquals(CommandMode.Run, CommandGate(console, store).mode)
            restored.revoke()
            assertEquals(CommandMode.Ask, CommandGate(console, store).mode)
        } finally {
            store.edit().clear().commit()
        }
    }

    @Test fun manualOutputCannotBeSubmittedAsModelResult(): Unit = runBlocking {
        val console = Console(context, this)
        val s = configured()
        val gate = CommandGate(console)
        gate.choose(s, CommandMode.Bypass)
        console.run("printf private", false, 5)
        val turn = s.pending()
        assertNull(gate.update(turn))
        console.finish()
        assertNull(gate.update(turn))
        console.finish()
        assertEquals(Request.ToolResult(10, context.uiString(R.string.exit_output, 7, "ready")), gate.update(turn))
        assertEquals(2, console.history.size)
    }
}

class CommandPermissionsTest {
    @get:Rule val ui = createComposeRule()

    @Test fun warningCanBeCancelledAndAccessRevoked(): Unit = runBlocking {
        val s = configured()
        val gate = CommandGate(Console(context, this))
        ui.setContent { DuskTheme { Column { CommandPermissions(s, gate) {} } } }
        ui.onNodeWithText("Bypass permissions").performClick()
        ui.onNodeWithText(s.settings.endpoint).assertIsDisplayed()
        ui.onNodeWithText(context.uiString(R.string.cancel)).performClick()
        ui.runOnIdle { assertEquals(CommandMode.Ask, gate.mode) }
        ui.onNodeWithText("Bypass permissions").performClick()
        ui.onNodeWithText(context.uiString(R.string.enable_all)).performClick()
        ui.runOnIdle { assertEquals(CommandMode.Bypass, gate.mode) }
        ui.onNodeWithText(context.uiString(R.string.ask)).performClick()
        ui.runOnIdle { assertEquals(CommandMode.Ask, gate.mode) }
    }
}
