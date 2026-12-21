// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

data class ToolResult(val exitCode: Int, val output: String) {
    val succeeded: Boolean get() = exitCode == 0

    /** The last line that says something, which is where FFmpeg puts the reason it stopped. */
    val lastLine: String get() = output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: "exit code $exitCode"
}

/** Runs the programs Encore depends on, the way Encore does: by name, from the PATH. */
open class Tools(
    private val path: String? = System.getenv("PATH"),
    private val timeout: Duration = Duration.ofSeconds(30),
) {
    /** Where the program is on the PATH, for the report; Encore itself just runs it by name. */
    open fun locate(program: String): Path? = path
        ?.split(File.pathSeparator)
        ?.filter { it.isNotBlank() }
        ?.map { Path.of(it, program) }
        ?.firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }

    /** Runs the command with stderr merged into stdout; null when the program is not there at all. */
    open fun run(command: List<String>, workDir: File? = null): ToolResult? {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).directory(workDir).start()
        } catch (_: IOException) {
            return null
        }
        process.outputStream.close()
        val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader().use { it.readText() } }
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return ToolResult(-1, "${command.first()} did not finish within ${timeout.toSeconds()} seconds")
        }
        return ToolResult(process.exitValue(), output.get(5, TimeUnit.SECONDS))
    }
}

data class ProgramVersion(
    /** The version as the program prints it, such as 9.0.2, n8.0.1 or N-121234-g1a2b3c. */
    val text: String,
    /** The FFmpeg release the build belongs to; null when the output says neither. */
    val major: Int?,
)

private val FFMPEG_VERSION = Regex("""^\S+ version (\S+)""", RegexOption.MULTILINE)
private val RELEASE = Regex("""^n?(\d+)\.\d+""")
private val LIBAVCODEC = Regex("""^\s*libavcodec\s+(\d+)\.""", RegexOption.MULTILINE)

/** libavcodec's major version moves with FFmpeg's: 60 is FFmpeg 6, 62 is FFmpeg 8, 63 is FFmpeg 9. */
private const val LIBAVCODEC_TO_FFMPEG = 54

/** Reads `ffmpeg -version` or `ffprobe -version`. Git builds (N-…) carry no release number, so libavcodec tells. */
fun parseFfmpegVersion(output: String): ProgramVersion? {
    val text = FFMPEG_VERSION.find(output)?.groupValues?.get(1) ?: return null
    val major = RELEASE.find(text)?.groupValues?.get(1)?.toInt()
        ?: LIBAVCODEC.find(output)?.groupValues?.get(1)?.toInt()?.minus(LIBAVCODEC_TO_FFMPEG)
    return ProgramVersion(text, major)
}

private val MEDIAINFO_VERSION = Regex("""v(\d+\.\d+(?:\.\d+)?)""")

fun parseMediaInfoVersion(output: String): String? = MEDIAINFO_VERSION.find(output)?.groupValues?.get(1)

private val ENCODER_LINE = Regex("""^\s*([VAS])[A-Z.]{5}\s+([A-Za-z0-9_-]+)\s""")
private val FILTER_LINE = Regex("""^\s*[A-Z.|]{1,4}\s+([A-Za-z0-9_]+)\s+[A-Z|N]*->[A-Z|N]*\s""")

/** The encoders in `ffmpeg -encoders`, name to type: V for video, A for audio, S for subtitles. */
fun parseEncoderTypes(output: String): Map<String, Char> = output.lineSequence()
    .mapNotNull { ENCODER_LINE.find(it)?.groupValues }
    .associate { it[2] to it[1].single() }

/** The filter names in `ffmpeg -filters`. */
fun parseFilters(output: String): Set<String> =
    output.lineSequence().mapNotNull { FILTER_LINE.find(it)?.groupValues?.get(1) }.toSet()

private val FILTER_NAME = Regex("""^[A-Za-z0-9_]+""")

/**
 * The names of the filters in a filtergraph, such as `[in]yadif=1,scale=1280:-2[out];[a]pan=stereo|c0=c0`.
 * Commas and semicolons inside quotes or after a backslash belong to a filter's options.
 */
fun filterNames(graph: String): Set<String> {
    val names = linkedSetOf<String>()
    val current = StringBuilder()
    var quoted = false
    var escaped = false
    fun flush() {
        val filter = current.toString().trim().replace(Regex("""^(\[[^]]*]\s*)+"""), "")
        FILTER_NAME.find(filter)?.let { names += it.value }
        current.clear()
    }
    for (char in graph) {
        when {
            escaped -> escaped = false

            char == '\\' -> escaped = true

            char == '\'' -> quoted = !quoted

            !quoted && (char == ',' || char == ';') -> {
                flush()
                continue
            }
        }
        current.append(char)
    }
    flush()
    return names
}
