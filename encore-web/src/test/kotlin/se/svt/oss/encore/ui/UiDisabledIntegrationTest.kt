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
    properties = ["encore-settings.security.enabled=false", "encore-settings.ui.enabled=false"],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
class UiDisabledIntegrationTest {

    @LocalServerPort
    var localPort = 0

    lateinit var client: WebTestClient

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$localPort").build()
    }

    @Test
    fun `nothing of the ui is served`() {
        for (path in listOf(UI_PATH, "${UI_PATH}index.html", "${UI_PATH}js/main.js", UI_SESSION_PATH)) {
            client.get().uri(path).exchange().expectStatus().isNotFound
        }
    }

    @Test
    fun `the api still works`() {
        client.get().uri("/encoreJobs").exchange().expectStatus().isOk
    }
}
