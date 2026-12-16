// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.sso

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.aot.DisabledInAotMode
import org.springframework.test.web.reactive.server.WebTestClient
import se.svt.oss.encore.RedisExtension
import se.svt.oss.encore.ui.UI_SESSION_PATH
import se.svt.oss.encore.ui.UI_SIGN_IN_PATH
import tools.jackson.databind.json.JsonMapper

/** With password sign-in off, people use the provider; api clients keep their basic auth. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["encore-settings.security.enabled=true", "encore-settings.ui.password-sign-in=false"],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
@DirtiesContext
// Its provider is a live HTTP server, which ahead-of-time test processing would start and never stop.
@DisabledInAotMode
class SsoOnlyIntegrationTest {

    companion object {
        private val provider = FakeOidcProvider()

        @JvmStatic
        @DynamicPropertySource
        fun providerProperties(registry: DynamicPropertyRegistry) = registerProvider(registry, provider)

        @JvmStatic
        @AfterAll
        fun stopProvider() = provider.close()
    }

    @LocalServerPort
    var localPort = 0

    lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$localPort").build()
    }

    @Test
    fun `only the provider is offered`() {
        client.get().uri(UI_SESSION_PATH)
            .exchange()
            .expectStatus().isOk
            .expectBody()
            .jsonPath("$.signIn.password").isEqualTo(false)
            .jsonPath("$.signIn.providers[0].id").isEqualTo("test")
    }

    @Test
    fun `password sign-in is not accepted`() {
        // With a valid session and CSRF token, so only the missing form sign-in can refuse it.
        val session = client.get().uri(UI_SESSION_PATH).exchange().expectBody().returnResult()
        val cookie = session.responseCookies.getFirst("JSESSIONID")!!.value
        val csrf = JsonMapper.builder().build().readTree(session.responseBody).path("csrf")

        val status = client.post().uri(UI_SIGN_IN_PATH)
            .headers {
                it.set(HttpHeaders.COOKIE, "JSESSIONID=$cookie")
                it.set(csrf.path("headerName").asString(), csrf.path("token").asString())
            }
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .bodyValue("username=admin&password=apw")
            .exchange()
            .expectBody().returnResult().status.value()

        assertThat(status).isNotEqualTo(204)
        client.get().uri(UI_SESSION_PATH)
            .headers { it.set(HttpHeaders.COOKIE, "JSESSIONID=$cookie") }
            .exchange()
            .expectBody().jsonPath("$.signedIn").isEqualTo(false)
    }

    @Test
    fun `api clients still use basic auth`() {
        client.get().uri("/encoreJobs")
            .headers { it.setBasicAuth("admin", "apw") }
            .exchange()
            .expectStatus().isOk
    }
}
