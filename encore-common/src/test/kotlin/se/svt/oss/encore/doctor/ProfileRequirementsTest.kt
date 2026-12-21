// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import se.svt.oss.encore.model.profile.AudioEncode
import se.svt.oss.encore.model.profile.DialogueEnhancement
import se.svt.oss.encore.model.profile.GenericVideoEncode
import se.svt.oss.encore.model.profile.Profile
import se.svt.oss.encore.model.profile.SimpleAudioEncode
import se.svt.oss.encore.model.profile.ThumbnailEncode
import se.svt.oss.encore.model.profile.ThumbnailMapEncode
import se.svt.oss.encore.model.profile.Vmaf
import se.svt.oss.encore.model.profile.X264Encode

class ProfileRequirementsTest {

    private val broadcast = Profile(
        name = "broadcast",
        description = null,
        deinterlaceFilter = "bwdif=mode=send_field",
        encodes = listOf(
            X264Encode(
                width = null,
                height = 720,
                twoPass = false,
                suffix = "_720",
                filters = listOf("hqdn3d=4,unsharp"),
                vmaf = Vmaf(enabled = true, refFilters = listOf("format=yuv420p")),
                audioEncodes = listOf(
                    AudioEncode(codec = "libfdk_aac", dialogueEnhancement = DialogueEnhancement.Dn(enabled = true)),
                    SimpleAudioEncode(codec = "copy"),
                ),
            ),
            GenericVideoEncode(
                width = null,
                height = null,
                twoPass = false,
                params = linkedMapOf(),
                audioEncode = null,
                suffix = "_hw",
                format = "mp4",
                codec = "h264_nvenc",
                enabled = false,
            ),
            AudioEncode(codec = "ac3", dialogueEnhancement = DialogueEnhancement.Native(enabled = true)),
            ThumbnailEncode(),
            ThumbnailMapEncode(format = "png"),
        ),
    )

    @Test
    fun `collects the encoders the enabled encodes use`() {
        val requirements = ProfileRequirements().apply { add("broadcast", broadcast) }

        assertThat(requirements.encoders.keys).containsExactly("libx264", "libfdk_aac", "ac3", "mjpeg", "png")
        assertThat(requirements.encoders["libfdk_aac"]).containsExactly("broadcast")
    }

    @Test
    fun `collects the filters of the profile, vmaf and dialogue enhancement`() {
        val requirements = ProfileRequirements().apply { add("broadcast", broadcast) }

        assertThat(requirements.filters.keys).contains(
            "bwdif", "hqdn3d", "unsharp", "libvmaf", "format", "dnenhance", "dialoguenhance",
            "channelsplit", "amerge", "sidechaincompress", "select", "tile",
        )
    }

    @Test
    fun `remembers every profile that needs something`() {
        val simple = Profile(name = "simple", description = null, encodes = listOf(AudioEncode(codec = "libfdk_aac")))
        val requirements = ProfileRequirements().apply {
            add("broadcast", broadcast)
            add("simple", simple)
        }

        assertThat(requirements.encoders["libfdk_aac"]).containsExactly("broadcast", "simple")
        assertThat(requirements.filters["yadif"]).containsExactly("simple")
        // Dialogue enhancement is off unless the profile turns it on.
        assertThat(requirements.filters["dialoguenhance"]).containsExactly("broadcast")
    }
}
