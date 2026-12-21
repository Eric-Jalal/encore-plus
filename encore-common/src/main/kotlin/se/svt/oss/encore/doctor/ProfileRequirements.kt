// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import se.svt.oss.encore.model.profile.AudioEncode
import se.svt.oss.encore.model.profile.AudioEncoder
import se.svt.oss.encore.model.profile.DialogueEnhancement
import se.svt.oss.encore.model.profile.OutputProducer
import se.svt.oss.encore.model.profile.Profile
import se.svt.oss.encore.model.profile.SimpleAudioEncode
import se.svt.oss.encore.model.profile.ThumbnailEncode
import se.svt.oss.encore.model.profile.ThumbnailMapEncode
import se.svt.oss.encore.model.profile.VideoEncode

/** Filters Encore puts in every FFmpeg command it builds, whatever the profile says. */
val CORE_FILTERS = listOf("split", "asplit", "scale", "setsar", "setdar", "setpts", "crop", "pad", "join", "pan", "aformat", "null")

/** What the profiles need from FFmpeg: encoder or filter name to the profiles that need it. */
class ProfileRequirements {
    val encoders = linkedMapOf<String, MutableSet<String>>()
    val filters = linkedMapOf<String, MutableSet<String>>()

    fun add(profileName: String, profile: Profile) {
        // Applied to interlaced inputs only, but those turn up sooner or later.
        graph(profileName, profile.deinterlaceFilter)
        profile.encodes.forEach { add(profileName, it) }
    }

    private fun add(profileName: String, encode: OutputProducer) {
        when (encode) {
            is VideoEncode -> if (encode.enabled) {
                encoder(profileName, encode.codec)
                encode.filters?.forEach { graph(profileName, it) }
                encode.vmaf?.takeIf { it.enabled }?.let { vmaf ->
                    filter(profileName, "libvmaf")
                    vmaf.refFilters.forEach { graph(profileName, it) }
                }
                encode.audioEncodes.ifEmpty { listOfNotNull(encode.audioEncode) }.forEach { add(profileName, it) }
            }

            is AudioEncoder -> audio(profileName, encode)

            is ThumbnailEncode -> if (encode.enabled) {
                encoder(profileName, "mjpeg")
                filter(profileName, "select")
            }

            is ThumbnailMapEncode -> if (encode.enabled) {
                imageEncoder(encode.format)?.let { encoder(profileName, it) }
                filter(profileName, "select")
                filter(profileName, "tile")
            }
        }
    }

    private fun audio(profileName: String, encode: AudioEncoder) {
        if (!encode.enabled) return
        when (encode) {
            is AudioEncode -> {
                encoder(profileName, encode.codec)
                encode.filters.forEach { graph(profileName, it) }
                dialogueEnhancement(profileName, encode.dialogueEnhancement)
            }

            is SimpleAudioEncode -> encoder(profileName, encode.codec)
        }
    }

    private fun dialogueEnhancement(profileName: String, enhancement: DialogueEnhancement) {
        if (!enhancement.enabled) return
        listOf("channelsplit", "amerge", "sidechaincompress").forEach { filter(profileName, it) }
        when (enhancement) {
            is DialogueEnhancement.Native ->
                if (enhancement.dialogueEnhanceStereo.enabled) filter(profileName, "dialoguenhance")

            is DialogueEnhancement.Dn -> filter(profileName, "dnenhance")
        }
    }

    private fun graph(profileName: String, graph: String) = filterNames(graph).forEach { filter(profileName, it) }

    private fun encoder(profileName: String, name: String) {
        if (name != "copy") encoders.getOrPut(name) { linkedSetOf() } += profileName
    }

    private fun filter(profileName: String, name: String) {
        filters.getOrPut(name) { linkedSetOf() } += profileName
    }

    private fun imageEncoder(format: String): String? = when (format.lowercase()) {
        "jpg", "jpeg" -> "mjpeg"
        "png" -> "png"
        "webp" -> "libwebp"
        else -> null
    }
}
