package dev.duskcode.app.background

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.PowerManager
import dev.duskcode.app.DuskApplication
import dev.duskcode.app.MainActivity
import dev.duskcode.app.R
import dev.duskcode.app.uiString
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

class StopAgent : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as DuskApplication).runs.stop(intent.data?.lastPathSegment)
    }
}

class AgentService : Service() {
    private val runs get() = (application as DuskApplication).runs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing: Job? = null
    private var renewal: Job? = null
    private val cpu by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Duskcode:Agent")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, uiString(R.string.agent_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        observing?.cancel()
        // A short request can finish before Android even delivers the start intent.
        observing = scope.launch {
            try {
                var started = false
                runs.progress.first { progress ->
                    if (!started || progress != null) {
                        startForeground(NOTIFICATION, notification(progress))
                        started = true
                    }
                    if (progress != null) setActive(!progress.waiting)
                    progress == null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                runs.unavailable()
            }
            setActive(false)
            stopSelfResult(startId)
            runs.result?.let { showResult(it) }
        }
        return START_NOT_STICKY
    }

    private fun setActive(active: Boolean) {
        if (!active) {
            renewal?.cancel()
            renewal = null
            if (cpu.isHeld) cpu.release()
        } else if (renewal == null) {
            renewal = scope.launch {
                while (isActive) {
                    cpu.acquire(10 * 60_000L)
                    delay(8 * 60_000L)
                }
            }
        }
    }

    private fun builder(description: String): Notification.Builder {
        val open = Intent(this, MainActivity::class.java).setAction(OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.terminal_window)
            .setContentTitle(uiString(R.string.agent_channel))
            .setContentText(description)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
    }

    private fun showResult(message: Int) {
        if (runs.visible || (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)) return
        getSystemService(NotificationManager::class.java).notify(RESULT,
            builder(uiString(message)).setAutoCancel(true).build())
    }

    private fun notification(progress: Progress?): Notification {
        val description = when {
            progress == null || progress.step == 0L -> uiString(R.string.agent_working)
            progress.waiting -> uiString(R.string.agent_waiting, progress.step)
            else -> uiString(R.string.agent_step, progress.step)
        }
        return builder(description)
            .setOngoing(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                if (progress != null) {
                    val stop = Intent(this@AgentService, StopAgent::class.java)
                        .setData(("duskcode:/" + progress.id).toUri())
                    val action = PendingIntent.getBroadcast(this@AgentService, 0, stop, PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, uiString(R.string.stop), action).build())
                }
            }.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        observing?.cancel()
        setActive(false)
        runs.stop(runs.progress.value?.id, timeout = true)
        stopSelf()
        showResult(R.string.agent_timeout)
    }

    override fun onDestroy() {
        scope.cancel()
        setActive(false)
        super.onDestroy()
    }

    companion object {
        const val OPEN = "dev.duskcode.android.OPEN_AGENT"
        internal const val NOTIFICATION = 81
        internal const val RESULT = 82
        private const val CHANNEL = "agent"
    }
}
