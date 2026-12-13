package dev.duskcode.app.terminal

import dev.duskcode.app.R
import dev.duskcode.app.uiString

import java.util.UUID

/** Run through exactly the same adapter as an interactive or approved model command. */
suspend fun Terminal.checkWorkspace(termux: Boolean, timeout: Int, root: String = ""): Execution {
    val id = UUID.randomUUID().toString()
    val dir = ".dusk-check-$id"
    val label = context.uiString(R.string.test_files, dir)
    fun failure(step: String, result: Execution) =
        Execution(label, context.uiString(R.string.check_failed, step, result.output), termux)

    val created = execute("umask 077 && mkdir $dir && cd $dir && printf '%s' $id > first && cat first", termux, timeout, root)
    if (created.output.trimEnd() != context.uiString(R.string.exit_output, 0, "$id")) return failure(context.uiString(R.string.create_step), created)
    val changed = execute("cd $dir && printf '%s' '-ok' >> first && mv first second && cat second", termux, timeout, root)
    if (changed.output.trimEnd() != context.uiString(R.string.exit_output, 0, "$id-ok")) return failure(context.uiString(R.string.edit_step), changed)
    val removed = execute("cd $dir && test -f second && rm second && cd .. && rmdir $dir && test ! -e $dir && printf 'clean'", termux, timeout, root)
    if (removed.output.trimEnd() != context.uiString(R.string.exit_output, 0, "clean")) return failure(context.uiString(R.string.clean_step), removed)
    val code = execute("printf 'stdout-test\\n'; printf 'stderr-test\\n' >&2; exit 7", termux, timeout, root)
    if (!code.output.startsWith(context.uiString(R.string.exit_output, 7, "")) || !code.output.contains("stdout-test") ||
        !code.output.contains("stderr-test")) return failure(context.uiString(R.string.streams_step), code)
    return Execution(label, context.uiString(R.string.check_success) +
        context.uiString(R.string.check_report, id), termux)
}
