// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ToolsTest {

    @Test
    fun `reads release, git tag and distribution versions`() {
        assertThat(parseFfmpegVersion("ffmpeg version 9.0.2 Copyright (c) 2000-2026 the FFmpeg developers"))
            .isEqualTo(ProgramVersion("9.0.2", 9))
        assertThat(parseFfmpegVersion("ffmpeg version n8.0.1-12-gabcdef0 Copyright (c) 2000-2025"))
            .isEqualTo(ProgramVersion("n8.0.1-12-gabcdef0", 8))
        assertThat(parseFfmpegVersion("ffmpeg version 6.1.1-3ubuntu5 Copyright (c) 2000-2023"))
            .isEqualTo(ProgramVersion("6.1.1-3ubuntu5", 6))
        assertThat(parseFfmpegVersion("ffprobe version 7.1.2 Copyright (c) 2007-2025")?.major).isEqualTo(7)
    }

    @Test
    fun `tells a git build's release from libavcodec`() {
        val output = """
            ffmpeg version N-121234-g1a2b3c4d5e-20261201 Copyright (c) 2000-2026 the FFmpeg developers
            libavutil      60. 20.100 / 60. 20.100
            libavcodec     62. 28.100 / 62. 28.100
        """.trimIndent()

        assertThat(parseFfmpegVersion(output)).isEqualTo(ProgramVersion("N-121234-g1a2b3c4d5e-20261201", 8))
    }

    @Test
    fun `no version when the output is not ffmpeg's`() {
        assertThat(parseFfmpegVersion("command not found")).isNull()
        assertThat(parseFfmpegVersion("ffmpeg version git-snapshot Copyright")).isEqualTo(ProgramVersion("git-snapshot", null))
    }

    @Test
    fun `reads the mediainfo version`() {
        assertThat(parseMediaInfoVersion("MediaInfo Command line, \nMediaInfoLib - v24.01")).isEqualTo("24.01")
        assertThat(parseMediaInfoVersion("MediaInfoLib - v23.10.1")).isEqualTo("23.10.1")
        assertThat(parseMediaInfoVersion("nothing here")).isNull()
    }

    @Test
    fun `reads encoders and their type, skipping the legend`() {
        val output = """
            Encoders:
             V..... = Video
             A..... = Audio
             S..... = Subtitle
             .F.... = Frame-level multithreading
             ------
             V....D libx264              libx264 H.264 / AVC / MPEG-4 AVC / MPEG-4 part 10 (codec h264)
             VFS..D mjpeg                MJPEG (Motion JPEG)
             A....D aac                  AAC (Advanced Audio Coding)
             A....D libfdk_aac           Fraunhofer FDK AAC (codec aac)
             S..... webvtt               WebVTT subtitle
        """.trimIndent()

        assertThat(parseEncoderTypes(output)).containsExactlyEntriesOf(
            linkedMapOf("libx264" to 'V', "mjpeg" to 'V', "aac" to 'A', "libfdk_aac" to 'A', "webvtt" to 'S'),
        )
    }

    @Test
    fun `reads filters, skipping the legend`() {
        val output = """
            Filters:
              T.. = Timeline support
              .S. = Slice threading
              A = Audio input/output
              | = Source or sink filter
              ------
             TS aap               AA->A      Apply Affine Projection algorithm to first audio stream.
             .. libvmaf           VV->V      Calculate the VMAF between two video streams.
             .. scale             V->V       Scale the input video size and/or convert the image format.
             .. testsrc2          |->V       Generate another test pattern.
             .. amovie            |->N       Read audio from a movie source.
        """.trimIndent()

        assertThat(parseFilters(output)).containsExactly("aap", "libvmaf", "scale", "testsrc2", "amovie")
    }

    @Test
    fun `finds the filters in a filtergraph`() {
        assertThat(filterNames("yadif=1,scale=1280:-2")).containsExactly("yadif", "scale")
        assertThat(filterNames("[in]crop=min(iw\\,ih*16/9):min(ih\\,iw/(16/9))[c];[c][logo]overlay=10:10[out]"))
            .containsExactly("crop", "overlay")
        assertThat(filterNames("drawtext=text='a, b; c':x=10,scale@small=320:-2")).containsExactly("drawtext", "scale")
        assertThat(filterNames("pan=stereo|c0=c0|c1=c1")).containsExactly("pan")
        assertThat(filterNames("")).isEmpty()
    }

    @Test
    fun `runs a program and reports a missing one as null`() {
        val tools = Tools()

        assertThat(tools.run(listOf("sh", "-c", "echo out; echo err >&2; exit 3"))).isEqualTo(ToolResult(3, "out\nerr\n"))
        assertThat(tools.run(listOf("encore-doctor-no-such-program"))).isNull()
        assertThat(tools.locate("sh")).isNotNull()
        assertThat(tools.locate("encore-doctor-no-such-program")).isNull()
    }

    @Test
    fun `stops a program that hangs`() {
        val result = Tools(timeout = java.time.Duration.ofMillis(300)).run(listOf("sleep", "10"))

        assertThat(result?.exitCode).isEqualTo(-1)
        assertThat(result?.output).contains("did not finish")
    }

    @Test
    fun `the last line is where ffmpeg says why it stopped`() {
        assertThat(ToolResult(1, "x265 [info]: something\nUnknown encoder 'libfdk_aac'\n\n").lastLine)
            .isEqualTo("Unknown encoder 'libfdk_aac'")
        assertThat(ToolResult(1, "").lastLine).isEqualTo("exit code 1")
    }
}
