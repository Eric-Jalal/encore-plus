// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.springframework.expression.ExpressionException
import se.svt.oss.encore.config.EncoreProperties
import se.svt.oss.encore.doctor.DoctorGroups.FFMPEG
import se.svt.oss.encore.doctor.DoctorGroups.PROFILES
import se.svt.oss.encore.doctor.DoctorGroups.PROGRAMS
import se.svt.oss.encore.doctor.DoctorGroups.STORAGE
import se.svt.oss.encore.model.EncoreJob
import se.svt.oss.encore.process.createTempDir
import se.svt.oss.encore.service.profile.ProfileService
import se.svt.oss.mediaanalyzer.MediaAnalyzer
import se.svt.oss.mediaanalyzer.file.AudioFile
import se.svt.oss.mediaanalyzer.file.VideoFile
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.InetAddress
import java.time.OffsetDateTime
import java.time.ZoneOffset

const val MIN_FFMPEG_MAJOR = 8

private const val GIB = 1024.0 * 1024 * 1024
private const val LOW_DISK_BYTES = 2 * 1024L * 1024 * 1024
private const val MAX_LISTED = 12

/** Hardware encoders need a device and its driver, which a plain test encode does not set up. */
private val HARDWARE_ENCODER = Regex("""_(nvenc|vaapi|qsv|amf|vulkan|v4l2m2m|videotoolbox|mediacodec|rkmpp|mf|d3d12va)$""")

/**
 * Checks that this machine has what Encore needs: the programs it runs, the encoders and filters its
 * profiles ask for, a Redis it can use and a temp folder it can write to. Run it with `doctor` as the
 * first argument of encore-web or encore-worker, or in encore-web through GET /doctor.
 */
class Doctor(
    private val app: String,
    private val encoreProperties: EncoreProperties?,
    private val profileService: ProfileService?,
    private val redis: RedisDoctor?,
    private val mediaAnalyzer: MediaAnalyzer,
    private val checkers: List<DoctorChecker> = emptyList(),
    private val tools: Tools = Tools(),
) {
    private class Programs(val ffmpeg: Ffmpeg?, val ffprobe: Boolean, val mediainfo: Boolean)

    private class Ffmpeg(val encoders: Map<String, Char>, val filters: Set<String>)

    @Synchronized
    fun run(): DoctorReport {
        val started = System.nanoTime()
        val checks = mutableListOf<DoctorCheck>()
        val workDir = try {
            createTempDir("encore-doctor").toFile()
        } catch (_: IOException) {
            null
        }
        try {
            val programs = programs(checks)
            analysis(checks, programs, workDir)
            val requirements = profiles(checks)
            programs.ffmpeg?.let { build(checks, it, requirements) }
            redis?.let { checks += it.check() }
            storage(checks)
            checkers.forEach { checker ->
                checks += try {
                    checker.check()
                } catch (e: Exception) {
                    listOf(fail(DoctorGroups.SETTINGS, checker.javaClass.simpleName, "the check itself failed: ${e.shortMessage()}"))
                }
            }
        } finally {
            workDir?.deleteRecursively()
        }
        return DoctorReport(
            status = checks.maxOfOrNull { it.status } ?: CheckStatus.OK,
            app = app,
            host = hostName(),
            system = system(),
            checkedAt = OffsetDateTime.now(ZoneOffset.UTC),
            durationMillis = (System.nanoTime() - started) / 1_000_000,
            checks = checks,
        )
    }

    private fun programs(checks: MutableList<DoctorCheck>): Programs {
        val ffmpegOutput = tools.run(listOf("ffmpeg", "-hide_banner", "-version"))
        val ffmpegVersion = ffmpegOutput?.let { parseFfmpegVersion(it.output) }
        checks += if (ffmpegOutput == null) {
            fail(
                PROGRAMS,
                "ffmpeg",
                "not found on the PATH",
                "Encore runs ffmpeg by name. Install FFmpeg $MIN_FFMPEG_MAJOR or newer where the user that runs Encore finds it, such as /usr/local/bin.",
            )
        } else {
            versionCheck("ffmpeg", ffmpegOutput, ffmpegVersion)
        }
        // An ffmpeg that does not run has no encoders worth listing; the row above already says why.
        val ffmpeg = ffmpegOutput?.takeIf { it.succeeded }?.let {
            Ffmpeg(
                encoders = parseEncoderTypes(tools.run(listOf("ffmpeg", "-hide_banner", "-encoders"))?.output.orEmpty()),
                filters = parseFilters(tools.run(listOf("ffmpeg", "-hide_banner", "-filters"))?.output.orEmpty()),
            )
        }

        val ffprobeOutput = tools.run(listOf("ffprobe", "-hide_banner", "-version"))
        checks += when {
            ffprobeOutput == null -> fail(
                PROGRAMS,
                "ffprobe",
                "not found on the PATH",
                "Encore reads every input with ffprobe. It comes with FFmpeg: install it from the same build as ffmpeg.",
            )

            else -> {
                val version = parseFfmpegVersion(ffprobeOutput.output)
                val check = versionCheck("ffprobe", ffprobeOutput, version)
                if (check.status == CheckStatus.OK && ffmpegVersion != null && version?.text != ffmpegVersion.text) {
                    warn(
                        PROGRAMS,
                        "ffprobe",
                        "${version?.text} while ffmpeg is ${ffmpegVersion.text}",
                        "They come from different FFmpeg builds. Install both from the same one.",
                    )
                } else {
                    check
                }
            }
        }

        val mediainfoOutput = tools.run(listOf("mediainfo", "--Version"))
        checks += if (mediainfoOutput == null || !mediainfoOutput.succeeded) {
            fail(
                PROGRAMS,
                "mediainfo",
                if (mediainfoOutput == null) "not found on the PATH" else "does not run: ${mediainfoOutput.lastLine}",
                "Encore reads every input with MediaInfo too. Install the mediainfo package (on RHEL and its rebuilds it is in EPEL).",
            )
        } else {
            ok(PROGRAMS, "mediainfo", "${parseMediaInfoVersion(mediainfoOutput.output) ?: "unknown version"} ${at("mediainfo")}")
        }
        return Programs(ffmpeg, ffprobeOutput?.succeeded == true, mediainfoOutput?.succeeded == true)
    }

    private fun versionCheck(program: String, result: ToolResult, version: ProgramVersion?): DoctorCheck {
        val where = at(program)
        return when {
            !result.succeeded -> fail(PROGRAMS, program, "found $where, but it does not run: ${result.lastLine}", "Reinstall FFmpeg; a static build has no libraries to go missing.")

            version == null -> warn(PROGRAMS, program, "found $where, but its version could not be read", "Encore needs FFmpeg $MIN_FFMPEG_MAJOR or newer.")

            version.major == null -> warn(PROGRAMS, program, "${version.text} $where, which does not say which FFmpeg release it is", "Encore needs FFmpeg $MIN_FFMPEG_MAJOR or newer.")

            version.major < MIN_FFMPEG_MAJOR -> fail(
                PROGRAMS,
                program,
                "${version.text} $where is too old",
                "Encore needs FFmpeg $MIN_FFMPEG_MAJOR or newer. Distribution packages often lag behind; a static build runs on any Linux.",
            )

            else -> ok(PROGRAMS, program, "${version.text} $where")
        }
    }

    private fun at(program: String) = tools.locate(program)?.let { "at $it" } ?: "on the PATH"

    /** Makes a short clip and reads it the way Encore reads every input, with ffprobe and MediaInfo together. */
    private fun analysis(checks: MutableList<DoctorCheck>, programs: Programs, workDir: File?) {
        if (programs.ffmpeg == null || !programs.ffprobe || !programs.mediainfo || workDir == null) return
        val clip = File(workDir, "doctor-clip.mp4")
        val made = tools.run(
            listOf(
                "ffmpeg", "-v", "error", "-nostdin", "-y",
                "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25:duration=1",
                "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=1",
                "-ac", "2", "-c:v", "mpeg4", "-c:a", "aac", "-shortest", clip.path,
            ),
        )
        if (made?.succeeded != true) {
            checks += warn(PROGRAMS, "analysis", "skipped: ffmpeg could not make a test clip: ${made?.lastLine}")
            return
        }
        checks += try {
            val file = mediaAnalyzer.analyze(clip.path)
            val video = (file as? VideoFile)?.videoStreams?.firstOrNull()
            val audio = (file as? AudioFile)?.audioStreams?.firstOrNull() ?: (file as? VideoFile)?.audioStreams?.firstOrNull()
            ok(
                PROGRAMS,
                "analysis",
                "ffprobe and mediainfo read a test clip: " +
                    listOfNotNull(video?.let { "${it.width}x${it.height} ${it.codec}" }, audio?.let { "${it.channels} channel ${it.codec}" }).joinToString(", "),
            )
        } catch (e: Exception) {
            fail(PROGRAMS, "analysis", "a test clip could not be read: ${e.shortMessage()}", "Encore analyses every input this way before it transcodes, so every job would fail.")
        }
    }

    private fun profiles(checks: MutableList<DoctorCheck>): ProfileRequirements {
        val requirements = ProfileRequirements()
        val service = profileService ?: return requirements
        val location = service.location.let { resource ->
            if (resource.isFile) resource.file.path else resource.description
        }
        val index = try {
            service.profileIndex()
        } catch (e: Exception) {
            checks += fail(
                PROFILES,
                "index",
                "could not read $location: ${e.shortMessage()}",
                "encore-settings.profile.location points at the file that names each profile and the file it is in.",
            )
            return requirements
        }
        if (index.isEmpty()) {
            checks += warn(PROFILES, "index", "$location names no profiles", "No job can run until it names at least one.")
            return requirements
        }
        checks += ok(PROFILES, "index", "$location names ${count(index.size, "profile")}")
        val read = mutableListOf<String>()
        val problems = mutableListOf<DoctorCheck>()
        index.forEach { (name, path) ->
            if (path.isNullOrBlank()) {
                problems += fail(PROFILES, name, "the index names no file for it", "Jobs that ask for this profile fail.")
                return@forEach
            }
            try {
                requirements.add(name, service.getProfile(EncoreJob(profile = name, outputFolder = "/tmp/encore-doctor", baseName = "doctor")))
                read += name
            } catch (e: Exception) {
                problems += if (e.hasCause<ExpressionException>()) {
                    warn(PROFILES, name, "uses values from the job (#{...}) that a test job does not have: ${e.shortMessage()}", "It is checked again when a job uses it.")
                } else {
                    fail(PROFILES, name, "could not be read: ${e.shortMessage()}", "Jobs that ask for this profile fail.")
                }
            }
        }
        if (read.isNotEmpty()) checks += ok(PROFILES, "read", list(read))
        checks += problems
        return requirements
    }

    private fun build(checks: MutableList<DoctorCheck>, ffmpeg: Ffmpeg, requirements: ProfileRequirements) {
        val passed = mutableListOf<String>()
        val problems = mutableListOf<DoctorCheck>()
        requirements.encoders.forEach { (encoder, profiles) ->
            val type = ffmpeg.encoders[encoder]
            if (type == null) {
                problems += fail(FFMPEG, encoder, "not in this FFmpeg build; ${neededBy(profiles)}", encoderHint(encoder))
                return@forEach
            }
            val trial = tools.run(trialEncode(encoder, type))
            when {
                trial?.succeeded == true -> passed += encoder

                HARDWARE_ENCODER.containsMatchIn(encoder) -> problems += warn(
                    FFMPEG,
                    encoder,
                    "in the build, but a test encode without the profile's device options failed: ${trial?.lastLine}",
                    "Hardware encoders also need the device and its driver, visible to the user that runs Encore (for example /dev/dri, or nvidia-smi working).",
                )

                else -> problems += fail(FFMPEG, encoder, "in the build, but a test encode failed: ${trial?.lastLine}; ${neededBy(profiles)}", encoderHint(encoder))
            }
        }
        if (passed.isNotEmpty()) checks += ok(FFMPEG, "encoders", "test encodes passed: ${passed.joinToString(", ")}")
        if (requirements.encoders.isEmpty()) checks += ok(FFMPEG, "encoders", "${ffmpeg.encoders.size} in the build; no profile asks for one yet")

        val needed = linkedMapOf<String, Set<String>>()
        CORE_FILTERS.forEach { needed[it] = emptySet() }
        requirements.filters.forEach { (filter, profiles) -> needed[filter] = profiles }
        val (present, missing) = needed.keys.partition { it in ffmpeg.filters }
        if (present.isNotEmpty()) {
            val share = if (missing.isEmpty()) "all ${present.size}" else "${present.size} of ${needed.size}"
            checks += ok(FFMPEG, "filters", "$share filters Encore and the profiles use are there")
        }
        missing.forEach { filter ->
            val profiles = needed.getValue(filter)
            val why = if (profiles.isEmpty()) "Encore uses it in every job" else neededBy(profiles)
            problems += fail(FFMPEG, filter, "filter not in this FFmpeg build; $why", filterHint(filter))
        }
        if ("drawtext" !in ffmpeg.filters) {
            problems += warn(FFMPEG, "drawtext", "filter not in this FFmpeg build; jobs with debugOverlay fail", "Build FFmpeg with --enable-libfreetype.")
        }
        checks += problems
    }

    private fun trialEncode(encoder: String, type: Char): List<String> = if (type == 'A') {
        listOf(
            "ffmpeg", "-v", "error", "-nostdin", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=0.5",
            "-ac", "2", "-c:a", encoder, "-f", "null", "-",
        )
    } else {
        listOf(
            "ffmpeg", "-v", "error", "-nostdin", "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25",
            "-frames:v", "10", "-c:v", encoder, "-f", "null", "-",
        )
    }

    private fun encoderHint(encoder: String): String = when (encoder) {
        "libfdk_aac" -> "libfdk_aac is non-free: build FFmpeg yourself with --enable-nonfree --enable-libfdk-aac (that build may not be redistributed), or use codec aac in the profile."
        "libx264", "libx265" -> "Use an FFmpeg built with --enable-gpl --enable-$encoder; static builds have it."
        else -> "Use an FFmpeg build that includes $encoder, or change the codec in the profile."
    }

    private fun filterHint(filter: String): String = when (filter) {
        "dnenhance" -> "dnenhance comes from SVT's patched FFmpeg (the ffmpeg-encore Homebrew formula); vanilla FFmpeg does not have it. Use type: native dialogue enhancement instead."
        "libvmaf" -> "Build FFmpeg with --enable-libvmaf (avoid libvmaf 3.2.0), or turn vmaf off in the profile."
        else -> "Use an FFmpeg build that includes the $filter filter."
    }

    private fun storage(checks: MutableList<DoctorCheck>) {
        val tmp = System.getenv("ENCORE_TMPDIR")?.let(::File) ?: File(System.getProperty("java.io.tmpdir"))
        checks += folder(
            "temp folder",
            tmp,
            "Encore writes temporary files here${if (encoreProperties?.localTemporaryEncode == true) ", and every encode while local-temporary-encode is on" else ""}. Set ENCORE_TMPDIR to use another folder.",
        )
        encoreProperties?.sharedWorkDir?.let {
            checks += folder("shared work folder", it, "Segmented encodes share their parts here (encore-settings.shared-work-dir); every instance needs it mounted.")
        }
    }

    private fun folder(name: String, dir: File, about: String): DoctorCheck {
        if (!dir.isDirectory) return fail(STORAGE, name, "$dir does not exist", about)
        val writable = try {
            File.createTempFile("encore-doctor", ".tmp", dir).delete()
        } catch (_: IOException) {
            false
        }
        if (!writable) return fail(STORAGE, name, "$dir is not writable for ${System.getProperty("user.name")}", about)
        val free = dir.usableSpace
        if (free < LOW_DISK_BYTES) return warn(STORAGE, name, "$dir has only ${gib(free)} free", about)
        return ok(STORAGE, name, "$dir, ${gib(free)} free")
    }

    private fun system(): String {
        val memory = (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)?.totalMemorySize
        return listOfNotNull(
            "${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}",
            "${Runtime.getRuntime().availableProcessors()} CPUs",
            memory?.let { "${gib(it)} memory" },
            "Java ${Runtime.version()}",
        ).joinToString(", ")
    }

    private fun hostName(): String = System.getenv("HOSTNAME")?.takeIf { it.isNotBlank() }
        ?: try {
            InetAddress.getLocalHost().hostName
        } catch (_: IOException) {
            "this host"
        }
}

private fun gib(bytes: Long) = "%.1f GiB".format(bytes / GIB)

private fun neededBy(profiles: Set<String>) =
    if (profiles.size == 1) "profile ${profiles.first()} needs it" else "profiles ${list(profiles)} need it"

private fun list(names: Collection<String>) =
    if (names.size <= MAX_LISTED) names.joinToString(", ") else names.take(MAX_LISTED).joinToString(", ") + " and ${names.size - MAX_LISTED} more"

private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean =
    generateSequence(this) { it.cause.takeIf { cause -> cause !== it } }.any { it is T }

/** The first line of the innermost message, short enough for one row of the report. */
internal fun Throwable.shortMessage(): String {
    val innermost = generateSequence(this) { it.cause.takeIf { cause -> cause !== it } }.last()
    val message = (innermost.message ?: message ?: innermost.javaClass.simpleName).lineSequence().first().trim()
    return if (message.length > 300) message.take(297) + "..." else message
}
