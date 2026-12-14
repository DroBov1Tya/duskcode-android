package dev.duskcode.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.duskcode.app.background.AgentService
import dev.duskcode.bridge.Request

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLanguage.localized(base))
    private val chat get() = (application as DuskApplication).chat
    private val runs get() = (application as DuskApplication).runs

    override fun onStart() {
        super.onStart()
        runs.visible = true
        getSystemService(android.app.NotificationManager::class.java).cancel(AgentService.RESULT)
    }

    override fun onStop() {
        runs.visible = false
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openRun(intent)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent { DuskTheme { Workspace(chat) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openRun(intent)
    }

    private fun openRun(intent: Intent) {
        if (intent.action != AgentService.OPEN) return
        val state = chat.state ?: return
        val id = state.generating ?: runs.lastChat ?: return
        if (id != state.active && state.chats.any { it.id == id }) chat.execute(Request.Select(id))
    }
}
