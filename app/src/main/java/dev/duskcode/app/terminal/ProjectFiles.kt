package dev.duskcode.app.terminal

import android.util.Base64
import dev.duskcode.bridge.*
import kotlinx.coroutines.*

internal fun quotePath(path: String) = "'" + path.replace("'", "'\\''") + "'"

internal fun validPath(path: String) = path.isNotBlank() && path.length <= 300 &&
    path.none { it.isISOControl() } && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

// Walk each component explicitly so a missing folder never falls back to HOME.
internal fun enterProject(path: String, create: Boolean = false): String {
    if (path.isEmpty()) return ""
    require(validPath(path))
    return path.split('/').joinToString("\n", postfix = "\n") {
        val part = quotePath("./$it")
        val make = if (create) "([ -d $part ] || mkdir $part) && " else ""
        "[ ! -L $part ] && ${make}cd $part || exit 125"
    }
}

private data class Files(val text: Map<String, String>, val skipped: Set<String>, val partial: Boolean)

// Only an explicitly assigned project is scanned. No shell interpolation of file contents.
// The byte and count limits keep both Termux's Binder result and the local diff bounded.
private val scan = """
    export LC_ALL=C
    find . \( -name '.*' ! -name . -o -name node_modules -o -name target -o -name build -o -name dist -o -name __pycache__ -o -name vendor \) -prune -o -type f -print0 |
    (
      n=0
      total=0
      while IFS= read -r -d '' file; do
        case "§file" in
          *.key|*.pem|*.p12|*.jks|*.keystore|*.db|*.sqlite*|*.lock|*.jar|*.apk|*.so|*.class|*.png|*.jpg|*.zip|*.env|*/credentials*|*/secrets*|*/local.properties) continue ;;
        esac
        n=§((n+1))
        if [ "§n" -gt 128 ]; then echo LIMIT; break; fi
        [ -f "§file" ] && [ ! -L "§file" ] || continue
        name=§(printf '%s' "§file" | base64 | tr -d '\n')
        size=§(wc -c < "§file") || { echo LIMIT; continue; }
        if [ "§size" -gt 32768 ] || [ §((total+size)) -gt 98304 ]; then
          printf '%s:-\n' "§name"
          continue
        fi
        total=§((total+size))
        printf '%s:' "§name"
        head -c 32769 "§file" | base64 | tr -d '\n'
        printf '\n'
      done
      echo END
    )
""".trimIndent().replace('§', '$')

private suspend fun Terminal.capture(root: String, termux: Boolean): Files? = withContext(Dispatchers.IO) {
    val result = shell(enterProject(root) + scan, termux, 8, 180000)
    if (result.code != 0 || !result.text.endsWith("END\n")) return@withContext null
    val text = linkedMapOf<String, String>()
    val skipped = mutableSetOf<String>()
    var partial = false
    for (line in result.text.lineSequence()) {
        if (line.isEmpty() || line == "END") continue
        if (line == "LIMIT" || ':' !in line) { partial = true; continue }
        val name = Base64.decode(line.substringBefore(':'), Base64.DEFAULT).decodeToString(throwOnInvalidSequence = true).removePrefix("./")
        val value = line.substringAfter(':')
        val bytes = if (value == "-") null else Base64.decode(value, Base64.DEFAULT)
        if (bytes == null || bytes.size > 32768 || 0.toByte() in bytes) skipped.add(name)
        else {
            val decoded = runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            if (decoded == null) skipped.add(name) else text[name] = decoded
        }
    }
    Files(text, skipped, partial)
}

private suspend fun Terminal.tryCapture(root: String, termux: Boolean): Files? = try {
    capture(root, termux)
} catch (e: Exception) {
    if (e is CancellationException) throw e
    null
}

internal suspend fun Terminal.tracked(root: String, termux: Boolean, action: suspend () -> Execution): Execution {
    if (root.isEmpty()) return action()
    val before = tryCapture(root, termux)
    val result = action()
    val after = tryCapture(root, termux)
    val changes = if (before == null || after == null) Changes(emptyList(), true) else {
        val ignore = before.skipped + after.skipped
        // Never invent creations or deletions when one inventory is incomplete.
        val left = before.text.filterKeys { it !in ignore && (!after.partial || it in after.text) }
        val right = after.text.filterKeys { it !in ignore && (!before.partial || it in before.text) }
        try {
            Bridge().diff(Request.Diff(left, right, before.partial || after.partial || ignore.isNotEmpty()))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Changes(emptyList(), true)
        }
    }
    return result.copy(report = result.report.copy(changes = changes))
}
