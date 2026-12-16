// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.model.profile

/** Literal text before the frame number in an ffmpeg image sequence pattern: a % in it is written as %%. */
internal fun imageSequencePrefix(text: String) = text.replace("%", "%%")
