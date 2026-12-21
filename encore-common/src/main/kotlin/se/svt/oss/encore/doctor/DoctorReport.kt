// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import java.time.OffsetDateTime

enum class CheckStatus { OK, WARN, FAIL }

/** One finding: what was checked, what was found and, when something is off, what to do about it. */
data class DoctorCheck(
    val group: String,
    val name: String,
    val status: CheckStatus,
    val detail: String,
    val hint: String? = null,
)

data class DoctorReport(
    /** The worst status of all checks. */
    val status: CheckStatus,
    val app: String,
    val host: String,
    val system: String,
    val checkedAt: OffsetDateTime,
    val durationMillis: Long,
    val checks: List<DoctorCheck>,
) {
    val problems: Int get() = checks.count { it.status == CheckStatus.FAIL }
    val warnings: Int get() = checks.count { it.status == CheckStatus.WARN }
}

/** Something outside encore-common that the doctor also checks, such as encore-web's sign-in settings. */
fun interface DoctorChecker {
    fun check(): List<DoctorCheck>
}

object DoctorGroups {
    const val SETTINGS = "Settings"
    const val PROGRAMS = "Programs"
    const val PROFILES = "Profiles"
    const val FFMPEG = "FFmpeg build"
    const val REDIS = "Redis"
    const val STORAGE = "Storage"
    const val SECURITY = "Security"
}

fun ok(group: String, name: String, detail: String) = DoctorCheck(group, name, CheckStatus.OK, detail)

fun warn(group: String, name: String, detail: String, hint: String? = null) =
    DoctorCheck(group, name, CheckStatus.WARN, detail, hint)

fun fail(group: String, name: String, detail: String, hint: String? = null) =
    DoctorCheck(group, name, CheckStatus.FAIL, detail, hint)

fun DoctorReport.summary(): String = when {
    problems > 0 -> "${count(problems, "problem")}${warnings.takeIf { it > 0 }?.let { " and ${count(it, "warning")}" }.orEmpty()}. " +
        "Jobs that need what is missing will fail until the problems are fixed."

    warnings > 0 -> "No problems, ${count(warnings, "warning")}."

    else -> "Everything Encore needs is in place."
}

internal fun count(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

/** The report as text for a terminal; [color] adds ANSI colors to the status labels. */
fun DoctorReport.toText(color: Boolean = false): String = buildString {
    appendLine("Encore doctor: $app on $host")
    appendLine(system)
    checks.groupBy { it.group }.forEach { (group, groupChecks) ->
        appendLine()
        appendLine(group)
        val width = groupChecks.maxOf { it.name.length }
        groupChecks.forEach { check ->
            append("  ").append(label(check.status, color)).append(' ')
            append(check.name.padEnd(width)).append("  ").appendLine(check.detail)
            check.hint?.let { append(" ".repeat(width + 11)).append("-> ").appendLine(it) }
        }
    }
    appendLine()
    append(summary())
    appendLine(" ($durationMillis ms)")
}

private fun label(status: CheckStatus, color: Boolean): String {
    val (text, ansi) = when (status) {
        CheckStatus.OK -> "[ OK ]" to "32"
        CheckStatus.WARN -> "[WARN]" to "33"
        CheckStatus.FAIL -> "[FAIL]" to "31"
    }
    return if (color) "\u001B[${ansi}m$text\u001B[0m" else text
}
