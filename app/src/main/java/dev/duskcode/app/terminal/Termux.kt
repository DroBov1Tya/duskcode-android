package dev.duskcode.app.terminal

import dev.duskcode.app.R
import dev.duskcode.app.uiString

import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object Termux {
    const val permission = "com.termux.permission.RUN_COMMAND"
    private const val action = "com.termux.RUN_COMMAND"
    internal val callbacks = ConcurrentHashMap<String, CompletableDeferred<ShellResult>>()

    fun installed(context: Context) = context.packageManager.getLaunchIntentForPackage("com.termux") != null
    fun granted(context: Context) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    suspend fun run(context: Context, command: String, timeout: Int, limit: Int): ShellResult {
        check(installed(context)) { context.uiString(R.string.install_termux) }
        check(granted(context)) { context.uiString(R.string.grant_termux) }
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<ShellResult>()
        // Only Termux receives this one-use capability. It must add the result bundle.
        val callback = PendingIntent.getBroadcast(context, 0,
            Intent(context, TermuxResult::class.java).setAction(id),
            PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        callbacks[id] = result
        try {
            val intent = Intent(action).setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("${action}_PATH", "/data/data/com.termux/files/usr/bin/timeout")
                .putExtra("${action}_ARGUMENTS", arrayOf("-k", "2", timeout.toString(), "bash", "-c", command))
                .putExtra("${action}_BACKGROUND", true)
                .putExtra("${action}_PENDING_INTENT", callback)
            checkNotNull(context.startService(intent)) { context.uiString(R.string.termux_unavailable) }
            val response = withTimeoutOrNull((timeout + 6) * 1000L) { result.await() }
                ?: return ShellResult(null, context.uiString(R.string.termux_timeout))
            return if (response.text.length <= limit) response else response.copy(
                text = response.text.take(limit) + context.uiString(R.string.truncated))
        } finally {
            callback.cancel()
            callbacks.remove(id)
        }
    }
}

class TermuxResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = Termux.callbacks.remove(intent.action ?: return) ?: return
        val data = intent.getBundleExtra("result")
        if (data == null) {
            result.complete(ShellResult(null, context.uiString(R.string.termux_empty)))
            return
        }
        val text = listOfNotNull(
            data.getString("errmsg"),
            data.getString("stdout"),
            data.getString("stderr")
        ).filter { it.isNotEmpty() }.joinToString("\n")
        result.complete(ShellResult(data.getInt("exitCode", -1), text))
    }
}
