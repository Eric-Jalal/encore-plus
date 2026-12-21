// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import se.svt.oss.encore.RedisExtension
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["encore-settings.security.enabled=true"],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
@DirtiesContext
class DoctorIntegrationTest {

    @LocalServerPort
    var localPort = 0

    lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer()
            .baseUrl("http://localhost:$localPort")
            .responseTimeout(Duration.ofSeconds(60))
            .build()
    }

    private fun get(username: String? = null, password: String? = null) = client.get().uri(DOCTOR_PATH)
        .headers { headers -> if (username != null && password != null) headers.setBasicAuth(username, password) }
        .accept(MediaType.APPLICATION_JSON)
        .exchange()

    private fun JsonNode.check(name: String): JsonNode =
        (0 until path("checks").size()).map { path("checks").get(it) }.single { it.path("name").asString() == name }

    @Test
    fun `an admin gets the report of this instance`() {
        val body = get("admin", "apw").expectStatus().isOk.expectBody().returnResult().responseBody
        val report = JsonMapper.builder().build().readTree(body)

        assertThat(report.path("app").asString()).isNotBlank()
        assertThat(report.check("ffmpeg").path("status").asString()).isEqualTo("OK")
        assertThat(report.check("analysis").path("status").asString()).isEqualTo("OK")
        assertThat(report.check("modules").path("detail").asString()).isEqualTo("JSON and Search answer")
        assertThat(report.check("access").path("detail").asString()).isEqualTo("on: 2 users (1 admin)")
        // The test profiles include broken ones on purpose.
        assertThat(report.check("test-invalid-location").path("status").asString()).isEqualTo("FAIL")
        assertThat(report.path("status").asString()).isEqualTo("FAIL")
        assertThat(report.path("problems").asInt()).isPositive()
    }

    @Test
    fun `a viewer may not run it`() {
        get("user", "upw").expectStatus().isForbidden
    }

    @Test
    fun `nor may anyone signed out`() {
        get().expectStatus().isUnauthorized
    }
}
