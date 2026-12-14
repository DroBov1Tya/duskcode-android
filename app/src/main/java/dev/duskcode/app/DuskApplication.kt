package dev.duskcode.app

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import dev.duskcode.app.background.AgentRuns

// One command gate and one poller for the process, even when Android replaces the UI.
class DuskApplication : Application(), ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    internal val runs by lazy { AgentRuns(this) }
    val chat by lazy {
        ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory.getInstance(this))[ChatViewModel::class.java]
    }
}
