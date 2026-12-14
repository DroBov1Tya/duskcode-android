package dev.duskcode.app

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.duskcode.bridge.Snapshot
import java.util.Locale

object AppLanguage {
    val tags = listOf("", "en", "ru")
    private fun prefs(context: Context) = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun current(context: Context): String {
        val tag = if (Build.VERSION.SDK_INT >= 33)
            context.getSystemService(LocaleManager::class.java).applicationLocales[0]?.language
        else prefs(context).getString("language", "")
        return tag?.takeIf { it in tags }.orEmpty()
    }

    fun apply(activity: Activity, tag: String) {
        if (tag !in tags || tag == current(activity)) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            prefs(activity).edit().putString("language", tag).apply()
            activity.recreate()
        }
    }

    fun localized(context: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return context
        val tag = current(context)
        if (tag.isEmpty()) return context
        return context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        })
    }
}

fun Context.uiString(id: Int, vararg args: Any?) = AppLanguage.localized(this).let {
    if (args.isEmpty()) it.getString(id) else it.getString(id, *args)
}

val Snapshot.title: String
    @Composable get() = chats.first { it.id == active }.title.ifBlank { stringResource(R.string.new_chat) }

val Snapshot.model: String
    @Composable get() = if (remote) settings.remoteModel else stringResource(R.string.connect)
