package dev.duskcode.app

import androidx.test.runner.AndroidJUnitRunner
import dev.duskcode.bridge.Bridge
import dev.duskcode.bridge.Request
import kotlinx.coroutines.runBlocking

class MockRunner : AndroidJUnitRunner() {
    override fun onStart() {
        // Bootstrap this instrumentation process with an ephemeral SQLite workspace.
        runBlocking {
            Bridge().execute(Request.Open(":memory:", targetContext.applicationInfo.nativeLibraryDir))
        }
        super.onStart()
    }
}
