// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import io.swagger.v3.oas.annotations.Operation
import org.springframework.aot.hint.annotation.RegisterReflectionForBinding
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

const val DOCTOR_PATH = "/doctor"

@RestController
@RegisterReflectionForBinding(DoctorReport::class, DoctorCheck::class)
class DoctorController(private val doctor: Doctor) {

    @Operation(
        summary = "Check the installation",
        description = "Runs the same checks as `java -jar encore-web.jar doctor` on this instance: ffmpeg, ffprobe " +
            "and mediainfo, the profiles and the encoders and filters they need (with a short test encode of " +
            "each encoder), Redis, the temp folder and the sign-in settings. Takes a few seconds. Admins only.",
        tags = ["doctor"],
    )
    @GetMapping(DOCTOR_PATH, produces = [MediaType.APPLICATION_JSON_VALUE])
    fun doctor(): DoctorReport = doctor.run()
}
