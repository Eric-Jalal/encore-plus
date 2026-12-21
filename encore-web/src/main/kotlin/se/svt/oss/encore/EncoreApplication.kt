// SPDX-FileCopyrightText: 2020 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import se.svt.oss.encore.doctor.DOCTOR_COMMAND
import se.svt.oss.encore.doctor.SecurityDoctorCheck
import se.svt.oss.encore.doctor.runDoctor
import kotlin.system.exitProcess

@SpringBootApplication
class EncoreApplication

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        DOCTOR_COMMAND -> exitProcess(runDoctor("encore-web", args, SecurityDoctorCheck::class.java))
        HASH_PASSWORD_COMMAND -> exitProcess(hashPassword())
    }
    runApplication<EncoreApplication>(*args)
}
