// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import se.svt.oss.encore.RedisExtension
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/** `java -jar encore-web.jar doctor`, run the way main runs it. */
@ExtendWith(RedisExtension::class)
class DoctorCommandTest {

    private fun doctor(vararg args: String): Pair<Int, String> {
        val buffer = ByteArrayOutputStream()
        val redis = System.getProperty("encore-settings.redis.uri")?.let { arrayOf("--encore-settings.redis.uri=$it") }.orEmpty()
        val code = runDoctor("encore-web", arrayOf(DOCTOR_COMMAND, *args, *redis), SecurityDoctorCheck::class.java, out = PrintStream(buffer, true))
        return code to buffer.toString()
    }

    @Test
    fun `prints the report with the application's own settings`() {
        val (code, output) = doctor("--spring.profiles.active=test", "--encore-settings.security.enabled=true")

        assertThat(output).startsWith("Encore doctor: encore-web on ")
        assertThat(output).contains("[ OK ] ffmpeg", "[ OK ] modules      JSON and Search answer", "[ OK ] access  on: 2 users (1 admin)")
        assertThat(output).contains("[FAIL] test-invalid-location")
        assertThat(code).isEqualTo(DOCTOR_PROBLEMS)
    }

    @Test
    fun `json for scripts`() {
        val (code, output) = doctor("--json", "--spring.profiles.active=test")
        val report = JsonMapper.builder().build().readTree(output)

        assertThat(report.path("app").asString()).isEqualTo("encore-web")
        assertThat(report.path("status").asString()).isEqualTo("FAIL")
        assertThat(report.path("checks").size()).isGreaterThan(5)
        assertThat(code).isEqualTo(DOCTOR_PROBLEMS)
    }

    @Test
    fun `settings Encore would not start with are a problem, and the rest is still checked`() {
        // Without the test profile there is no encore-settings.profile.location at all.
        val (code, output) = doctor()

        assertThat(output).contains(
            "Settings\n  [FAIL] settings  encore-settings.profile.location is not set\n",
            "[ OK ] ffmpeg",
        )
        assertThat(code).isEqualTo(DOCTOR_PROBLEMS)
    }
}
