package dev.duskcode.app

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.duskcode.app.background.AgentService
import dev.duskcode.app.terminal.CommandMode
import dev.duskcode.bridge.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Only the provider is simulated. The poller, command gate, shell, notification and service are real.
class BackgroundTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val app get() = runner.targetContext.applicationContext as DuskApplication
    private val power get() = app.getSystemService(PowerManager::class.java)
    private fun shell(text: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        runner.uiAutomation.executeShellCommand(text)
    ).bufferedReader().use { it.readText() }
    private fun held() = shell("dumpsys power").lineSequence().any {
        "Duskcode:Agent" in it && "PARTIAL_WAKE_LOCK" in it
    }
    private fun notice(id: Int = AgentService.NOTIFICATION) =
        app.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == id }?.notification

    private fun await(label: String, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10000
        while (!ready()) {
            assertTrue(label, SystemClock.elapsedRealtime() < end)
            SystemClock.sleep(50)
        }
    }

    private class Fixture(val start: Snapshot) : ChatBridge by Bridge() {
        @Volatile var enabled = false
        @Volatile var stopped = 0
        val results = mutableListOf<String>()
        override suspend fun execute(request: Request): Snapshot = when (request) {
            is Request.Open -> start
            is Request.Send -> start.copy(generating = start.active)
            Request.Stop -> { stopped++; start }
            else -> error("Unexpected request")
        }
        override suspend fun poll(current: Snapshot): Snapshot {
            if (!enabled || current.command != null) return current
            if (results.size == 2) return start
            val step = 101L + results.size
            return current.copy(command = Command(step, "sleep 1; printf result$step",
                start.settings.endpoint, false, 5, step = step))
        }
        override suspend fun submit(current: Snapshot, request: Request.ToolResult): Snapshot {
            results.add(request.output)
            return current.copy(command = null)
        }
    }

    private fun exercise(test: (ChatViewModel, Fixture, ActivityScenario<MainActivity>) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("screenOff") == "true")
        assumeTrue(Build.HARDWARE.contains("ranchu") || Build.MODEL.contains("sdk_gphone"))
        val initial = runBlocking { Bridge().execute(Request.Open(":memory:", app.applicationInfo.nativeLibraryDir)) }
        val fixture = Fixture(initial.copy(remote = true, settings = initial.settings.copy(
            terminalTool = true, termux = false, endpoint = "https://fixture.test/v1", limitSource = "server", steps = 0)))
        val activity = ActivityScenario.launch(MainActivity::class.java)
        lateinit var vm: ChatViewModel
        runner.runOnMainSync { vm = ChatViewModel(app, fixture, null) }
        try {
            test(vm, fixture, activity)
        } finally {
            if (!power.isInteractive) shell("input keyevent 224")
            shell("wm dismiss-keyguard")
            runner.runOnMainSync { if (vm.state?.generating != null) vm.execute(Request.Stop) }
            activity.close()
        }
    }

    @Test fun continuesAfterActivityClosesWithScreenOff() = exercise { vm, fixture, activity ->
        runner.runOnMainSync {
            vm.commands.choose(fixture.start, CommandMode.Bypass)
            vm.execute(Request.Send("private prompt"))
        }
        await("foreground service") { notice() != null && held() }
        assertTrue(notice()!!.flags and Notification.FLAG_FOREGROUND_SERVICE != 0)
        activity.close()
        shell("input keyevent 223")
        await("display off") { !power.isInteractive }
        fixture.enabled = true
        await("step during sleep") { app.runs.progress.value?.step == 101L && held() }
        assertFalse(notice()!!.extras.getCharSequence(Notification.EXTRA_TEXT)!!.contains("printf"))
        await("finished while asleep") { app.runs.progress.value == null && notice() == null && !held() }
        await("private completion notification") {
            notice(AgentService.RESULT)?.extras?.getCharSequence(Notification.EXTRA_TEXT) == app.uiString(R.string.agent_done)
        }
        assertFalse(power.isInteractive)
        assertEquals(0, fixture.stopped)
        assertEquals(listOf(101, 102).map { app.uiString(R.string.exit_output, 0, "result$it") }, fixture.results)
    }

    @Test fun reviewReleasesCpuAndStopOnlyAffectsMatchingRun() = exercise { vm, fixture, _ ->
        fixture.enabled = true
        runner.runOnMainSync { vm.execute(Request.Send("private prompt")) }
        await("manual review") { app.runs.progress.value?.waiting == true && notice() != null && !held() }
        val previous = notice()!!.actions.single().actionIntent
        previous.send()
        await("cancelled") { fixture.stopped == 1 && notice() == null }
        fixture.enabled = false
        runner.runOnMainSync { vm.execute(Request.Send("next")) }
        await("second run") { notice() != null && held() }
        previous.send()
        SystemClock.sleep(300)
        assertEquals(1, fixture.stopped)
        notice()!!.actions.single().actionIntent.send()
        await("cleaned up") { fixture.stopped == 2 && !held() && notice() == null }
        assertNull(notice(AgentService.RESULT))
        assertTrue(fixture.results.isEmpty())
        assertTrue(vm.console.history.isEmpty())
    }

    @Test fun manualCommandReacquiresCpuThenWaitsForOutputReview() = exercise { vm, fixture, _ ->
        fixture.enabled = true
        runner.runOnMainSync { vm.execute(Request.Send("manual")) }
        await("first review") { app.runs.progress.value?.waiting == true && !held() && notice() != null }
        runner.runOnMainSync {
            val command = vm.state!!.command!!
            vm.console.run(command.text, false, command.timeout, command)
        }
        await("approved command holds CPU") { app.runs.progress.value?.waiting == false && held() }
        await("waiting to share result") { app.runs.progress.value?.waiting == true && !held() }
        assertTrue(fixture.results.isEmpty())
        runner.runOnMainSync {
            val (id, result) = vm.console.reviewed!!
            vm.execute(Request.ToolResult(id, result.output))
        }
        await("next step requires another approval") {
            app.runs.progress.value?.let { it.waiting && it.step == 102L } == true && !held()
        }
        assertEquals(1, fixture.results.size)
        runner.runOnMainSync { vm.execute(Request.Stop) }
        await("idle") { fixture.stopped == 1 && !held() && notice() == null }
    }
}
