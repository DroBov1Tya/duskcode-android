package dev.duskcode.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.duskcode.app.terminal.Terminal
import dev.duskcode.app.terminal.checkWorkspace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTerminalTest {
    @Test fun workspaceRoundtrip(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val termux = InstrumentationRegistry.getArguments().getString("termux") == "true"
        val result = Terminal(context).checkWorkspace(termux, 12)
        assertTrue(result.output.take(500), result.output.startsWith(context.uiString(R.string.check_success)))
        android.util.Log.i("DuskCheck", "termux=$termux\n${result.output}")
    }
}
