// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.core.io.FileSystemResource
import se.svt.oss.encore.config.ProfileProperties
import se.svt.oss.encore.service.profile.ProfileService
import se.svt.oss.mediaanalyzer.MediaAnalyzer
import se.svt.oss.mediaanalyzer.file.AudioStream
import se.svt.oss.mediaanalyzer.file.VideoFile
import se.svt.oss.mediaanalyzer.file.VideoStream
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.dataformat.yaml.YAMLMapper
import java.io.File
import java.nio.file.Path

private const val ENCODERS = """
 ------
 V....D libx264              libx264 H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (codec h264)
 V....D h264_vaapi           H.264/AVC (VAAPI) (codec h264)
 V....D mpeg4                MPEG-4 part 2
 A....D aac                  AAC (Advanced Audio Coding)
"""

private val FILTERS = (CORE_FILTERS + "yadif" + "drawtext").joinToString("\n") { " .. %-16s V->V       a filter".format(it) }

/** Programs that answer as told; a command for a program left out fails as if it were not installed. */
private class FakeTools(
    private val versions: Map<String, String>,
    private val failingEncoders: Set<String> = emptySet(),
    private val filters: String = FILTERS,
) : Tools() {
    val commands = mutableListOf<List<String>>()

    override fun locate(program: String): Path? = if (program in versions) Path.of("/opt/bin", program) else null

    override fun run(command: List<String>, workDir: File?): ToolResult? {
        commands += command
        val program = command.first()
        val version = versions[program] ?: return null
        return when {
            command.getOrNull(2) == "-version" || command.getOrNull(1) == "--Version" -> ToolResult(0, version)
            command.getOrNull(2) == "-encoders" -> ToolResult(0, ENCODERS)
            command.getOrNull(2) == "-filters" -> ToolResult(0, filters)
            failingEncoders.any { it in command } -> ToolResult(1, "[vost#0:0] Error while opening encoder\nConversion failed!")
            else -> ToolResult(0, "")
        }
    }
}

class DoctorTest {

    private val mediaAnalyzer = mockk<MediaAnalyzer> {
        every { analyze(any(), any(), any(), any()) } returns mockk<VideoFile> {
            every { videoStreams } returns listOf(
                mockk<VideoStream> {
                    every { width } returns 320
                    every { height } returns 240
                    every { codec } returns "mpeg4"
                },
            )
            every { audioStreams } returns listOf(
                mockk<AudioStream> {
                    every { channels } returns 2
                    every { codec } returns "aac"
                },
            )
        }
    }

    private val installed = mapOf(
        "ffmpeg" to "ffmpeg version 9.0.2 Copyright (c) 2000-2026 the FFmpeg developers",
        "ffprobe" to "ffprobe version 9.0.2 Copyright (c) 2007-2026 the FFmpeg developers",
        "mediainfo" to "MediaInfo Command line, \nMediaInfoLib - v24.01",
    )

    private fun doctor(tools: Tools, profileService: ProfileService? = null, checkers: List<DoctorChecker> = emptyList()) =
        Doctor("encore-test", null, profileService, null, mediaAnalyzer, checkers, tools)

    private fun DoctorReport.check(name: String) = checks.single { it.name == name }

    @Test
    fun `all is well`() {
        val report = doctor(FakeTools(installed)).run()

        assertThat(report.status).isEqualTo(CheckStatus.OK)
        assertThat(report.check("ffmpeg").detail).isEqualTo("9.0.2 at /opt/bin/ffmpeg")
        assertThat(report.check("mediainfo").detail).isEqualTo("24.01 at /opt/bin/mediainfo")
        assertThat(report.check("analysis").detail).isEqualTo("ffprobe and mediainfo read a test clip: 320x240 mpeg4, 2 channel aac")
        assertThat(report.check("filters").detail).isEqualTo("all ${CORE_FILTERS.size} filters Encore and the profiles use are there")
        assertThat(report.check("temp folder").status).isEqualTo(CheckStatus.OK)
        assertThat(report.app).isEqualTo("encore-test")
    }

    @Test
    fun `nothing installed`() {
        val report = doctor(FakeTools(emptyMap())).run()

        assertThat(report.status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.checks.filter { it.group == DoctorGroups.PROGRAMS }.map { it.name to it.status })
            .containsExactly("ffmpeg" to CheckStatus.FAIL, "ffprobe" to CheckStatus.FAIL, "mediainfo" to CheckStatus.FAIL)
        assertThat(report.check("ffmpeg").detail).isEqualTo("not found on the PATH")
        assertThat(report.checks.none { it.group == DoctorGroups.FFMPEG }).isTrue()
    }

    @Test
    fun `an ffmpeg older than 8 is a problem, an ffprobe from another build a warning`() {
        val old = doctor(FakeTools(installed + ("ffmpeg" to "ffmpeg version 6.1.1-3ubuntu5 Copyright"))).run()
        assertThat(old.check("ffmpeg").status).isEqualTo(CheckStatus.FAIL)
        assertThat(old.check("ffmpeg").detail).isEqualTo("6.1.1-3ubuntu5 at /opt/bin/ffmpeg is too old")

        val mixed = doctor(FakeTools(installed + ("ffprobe" to "ffprobe version 8.0 Copyright"))).run()
        assertThat(mixed.check("ffprobe").status).isEqualTo(CheckStatus.WARN)
        assertThat(mixed.check("ffprobe").detail).isEqualTo("8.0 while ffmpeg is 9.0.2")
    }

    @Test
    fun `what the profiles need and the build lacks`(@TempDir dir: File) {
        dir.resolve("profiles.yml").writeText("web: web.yml\nbroken: broken.yml\nparams: params.yml\n")
        dir.resolve("web.yml").writeText(
            """
            name: web
            encodes:
              - type: X264Encode
                suffix: _720
                height: 720
                twoPass: false
                vmaf:
                  enabled: true
                audioEncode:
                  type: AudioEncode
                  codec: libfdk_aac
              - type: VideoEncode
                codec: h264_vaapi
                suffix: _hw
                height: 720
                twoPass: false
                format: mp4
                params: {}
            """.trimIndent(),
        )
        dir.resolve("broken.yml").writeText("name: broken\nencodes:\n  - type: NoSuchEncode\n")
        dir.resolve("params.yml").writeText("name: params\nencodes:\n  - type: SimpleAudioEncode\n    suffix: _#{profileParams['tag'].toUpperCase()}\n")
        val tools = FakeTools(installed, failingEncoders = setOf("libx264", "h264_vaapi"))

        val report = doctor(tools, profileService(dir)).run()

        assertThat(report.status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.check("index").detail).isEqualTo("${dir.resolve("profiles.yml")} names 3 profiles")
        assertThat(report.check("read").detail).isEqualTo("web")
        assertThat(report.check("broken").status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.check("broken").detail).contains("NoSuchEncode")
        assertThat(report.check("params").status).isEqualTo(CheckStatus.WARN)
        assertThat(report.check("libfdk_aac").status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.check("libfdk_aac").detail).isEqualTo("not in this FFmpeg build; profile web needs it")
        assertThat(report.check("libfdk_aac").hint).contains("--enable-libfdk-aac")
        assertThat(report.check("libx264").status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.check("libx264").detail).isEqualTo("in the build, but a test encode failed: Conversion failed!; profile web needs it")
        assertThat(report.check("h264_vaapi").status).isEqualTo(CheckStatus.WARN)
        assertThat(report.check("libvmaf").detail).isEqualTo("filter not in this FFmpeg build; profile web needs it")
        assertThat(tools.commands).anyMatch { it.containsAll(listOf("-c:v", "libx264")) }
    }

    @Test
    fun `an ffmpeg that does not run is one problem, not one per encoder`() {
        val broken = object : Tools() {
            override fun locate(program: String): Path? = Path.of("/opt/bin", program)
            override fun run(command: List<String>, workDir: File?) =
                if (command.first() == "ffmpeg") ToolResult(127, "error while loading shared libraries: libx264.so.164") else FakeTools(installed).run(command, workDir)
        }

        val report = doctor(broken).run()

        assertThat(report.check("ffmpeg").detail).isEqualTo("found at /opt/bin/ffmpeg, but it does not run: error while loading shared libraries: libx264.so.164")
        assertThat(report.checks.none { it.group == DoctorGroups.FFMPEG }).isTrue()
        assertThat(report.checks.none { it.name == "analysis" }).isTrue()
    }

    @Test
    fun `without drawtext only jobs with a debug overlay fail`() {
        val report = doctor(FakeTools(installed, filters = FILTERS.lines().filterNot { "drawtext" in it }.joinToString("\n"))).run()

        assertThat(report.status).isEqualTo(CheckStatus.WARN)
        assertThat(report.check("drawtext").detail).isEqualTo("filter not in this FFmpeg build; jobs with debugOverlay fail")
    }

    @Test
    fun `a checker that throws is reported, not fatal`() {
        val report = doctor(FakeTools(installed), checkers = listOf(DoctorChecker { error("boom") })).run()

        assertThat(report.checks.last().status).isEqualTo(CheckStatus.FAIL)
        assertThat(report.checks.last().detail).isEqualTo("the check itself failed: boom")
    }

    @Test
    fun `the report as text`() {
        val report = doctor(FakeTools(installed + ("ffmpeg" to "ffmpeg version 6.1 Copyright"))).run()
        val text = report.toText()

        assertThat(text).startsWith("Encore doctor: encore-test on ")
        assertThat(text).contains("Programs\n  [FAIL] ffmpeg     6.1 at /opt/bin/ffmpeg is too old\n")
        assertThat(text).contains("-> Encore needs FFmpeg 8 or newer.")
        assertThat(text).contains("1 problem")
        assertThat(report.toText(color = true)).contains("\u001B[31m[FAIL]\u001B[0m")
    }

    private fun profileService(dir: File) = ProfileService(
        ProfileProperties(location = FileSystemResource(dir.resolve("profiles.yml"))),
        JsonMapper.builder().build(),
        YAMLMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).findAndAddModules().build(),
    )
}
