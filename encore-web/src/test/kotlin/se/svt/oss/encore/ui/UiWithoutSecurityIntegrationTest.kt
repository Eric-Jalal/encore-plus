// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.ui

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import se.svt.oss.encore.RedisExtension

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["encore-settings.security.enabled=false"],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
class UiWithoutSecurityIntegrationTest {

    @LocalServerPort
    var localPort = 0

    lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$localPort").build()
    }

    @Test
    fun `everyone may do everything and nobody signs in`() {
        client.get().uri(UI_SESSION_PATH)
            .exchange()
            .expectStatus().isOk
            .expectBody()
            .jsonPath("$.securityEnabled").isEqualTo(false)
            .jsonPath("$.roles[0]").isEqualTo("ADMIN")
            .jsonPath("$.roles[1]").isEqualTo("USER")
            .jsonPath("$.signIn.password").isEqualTo(false)
            .jsonPath("$.csrf").doesNotExist()
    }

    @Test
    fun `ui page is served`() {
        client.get().uri(UI_PATH).exchange().expectStatus().isOk
    }
}
