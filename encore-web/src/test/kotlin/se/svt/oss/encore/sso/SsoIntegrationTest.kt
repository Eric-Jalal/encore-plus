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
import org.springframework.web.util.UriComponentsBuilder
import se.svt.oss.encore.RedisExtension
import se.svt.oss.encore.ui.UI_PATH
import se.svt.oss.encore.ui.UI_SESSION_PATH
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLDecoder

/** Signs in through a real OpenID Connect authorization code flow, against [FakeOidcProvider]. */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "encore-settings.security.enabled=true",
        "encore-settings.security.sso.admin[0].claim=email",
        "encore-settings.security.sso.admin[0].values[0]=alice@example.com",
        "encore-settings.security.sso.user[0].provider=test",
        "encore-settings.security.sso.user[0].claim=groups",
        "encore-settings.security.sso.user[0].values[0]=encore-viewers",
        "encore-settings.security.sso.user[1].claim=realm_access.roles",
        "encore-settings.security.sso.user[1].values[0]=encore-user",
    ],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
@DirtiesContext
// Its provider is a live HTTP server, which ahead-of-time test processing would start and never stop.
@DisabledInAotMode
class SsoIntegrationTest {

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

    private val jsonMapper = JsonMapper.builder().build()

    private val job = """
        {"profile":"program","baseName":"sso_test","outputFolder":"/tmp/sso","inputs":[{"type":"AudioVideo","uri":"/in/file.mp4"}]}
    """.trimIndent()

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$localPort").build()
        provider.reset()
    }

    @Test
    fun `session offers the provider and the password form`() {
        val session = SsoBrowser(client).session()

        assertThat(session.path("signIn").path("providers").get(0).path("id").asString()).isEqualTo("test")
        assertThat(session.path("signIn").path("providers").get(0).path("name").asString()).isEqualTo("Test IdP")
        assertThat(session.path("signIn").path("password").asBoolean()).isTrue()
    }

    @Test
    fun `a verified email on the admin list signs in as admin`() {
        val browser = SsoBrowser(client)
        val landing = browser.signInThroughProvider(provider, mapOf("email" to "alice@example.com", "email_verified" to true))

        assertThat(landing).endsWith(UI_PATH)
        val session = browser.session()
        assertThat(session.path("signedIn").asBoolean()).isTrue()
        assertThat(session.path("username").asString()).isEqualTo("alice@example.com")
        assertThat(strings(session.path("roles"))).containsExactly("ADMIN", "USER")
        assertThat(browser.post("/encoreJobs", job)).isEqualTo(201)
    }

    @Test
    fun `a group in a list claim gives the user role`() {
        val browser = SsoBrowser(client)
        browser.signInThroughProvider(
            provider,
            mapOf("email" to "bob@example.com", "email_verified" to true, "groups" to listOf("staff", "encore-viewers")),
        )

        assertThat(strings(browser.session().path("roles"))).containsExactly("USER")
        assertThat(browser.get("/encoreJobs")).isEqualTo(200)
        assertThat(browser.post("/encoreJobs", job)).isEqualTo(403)
    }

    @Test
    fun `a nested claim gives the user role`() {
        val browser = SsoBrowser(client)
        browser.signInThroughProvider(
            provider,
            mapOf("preferred_username" to "carol", "realm_access" to mapOf("roles" to listOf("encore-user"))),
        )

        val session = browser.session()
        assertThat(session.path("username").asString()).isEqualTo("carol")
        assertThat(strings(session.path("roles"))).containsExactly("USER")
    }

    @Test
    fun `an unverified email on the admin list gives no access`() {
        val browser = SsoBrowser(client)
        browser.signInThroughProvider(provider, mapOf("email" to "alice@example.com", "email_verified" to false))

        val session = browser.session()
        assertThat(session.path("signedIn").asBoolean()).isTrue()
        assertThat(session.path("roles").size()).isZero()
        assertThat(browser.get("/encoreJobs")).isEqualTo(403)
    }

    @Test
    fun `an ID token signed with another key is refused`() {
        provider.signingKey = provider.otherKey()
        val browser = SsoBrowser(client)
        val landing = browser.signInThroughProvider(provider, mapOf("email" to "alice@example.com", "email_verified" to true))

        assertThat(landing).endsWith("$UI_PATH?sign-in-error")
        assertThat(browser.session().path("signedIn").asBoolean()).isFalse()
    }

    private fun strings(node: JsonNode): List<String> = (0 until node.size()).map { node.get(it).asString() }

    /** A browser for the provider flow: follows no redirects itself and keeps the session cookie. */
    inner class SsoBrowser(private val client: WebTestClient) {
        private var cookie: String? = null
        private var csrfHeader: String? = null
        private var csrfToken: String? = null

        /** Runs the authorization code flow and returns where Encore sends the browser at the end. */
        fun signInThroughProvider(provider: FakeOidcProvider, claims: Map<String, Any>): String {
            val start = get("/oauth2/authorization/test", expectRedirect = true)
            val authorize = UriComponentsBuilder.fromUri(start).build().queryParams
            assertThat(start.toString()).startsWith("${provider.issuer}/authorize")
            assertThat(decode(authorize.getFirst("client_id"))).isEqualTo(provider.clientId)

            provider.nonce = decode(authorize.getFirst("nonce"))
            provider.claims = claims
            val callback = UriComponentsBuilder.fromUriString(decode(authorize.getFirst("redirect_uri")))
                .queryParam("code", "test-code")
                .queryParam("state", decode(authorize.getFirst("state")))
                .build().toUri()
            return get(callback.toString(), expectRedirect = true).toString()
        }

        fun session(): JsonNode {
            val result = client.get().uri(UI_SESSION_PATH)
                .headers(::headers)
                .exchange()
                .expectStatus().isOk
                .expectBody().returnResult()
            keepCookie(result.responseCookies.getFirst(SESSION_COOKIE)?.value)
            val body = jsonMapper.readTree(result.responseBody)
            csrfHeader = body.path("csrf").path("headerName").asString(null)
            csrfToken = body.path("csrf").path("token").asString(null)
            return body
        }

        fun get(path: String): Int = client.get().uri(path).headers(::headers).exchange()
            .expectBody().returnResult().status.value()

        fun post(path: String, body: String): Int {
            session()
            return client.post().uri(path)
                .headers { headers ->
                    headers(headers)
                    headers.set(csrfHeader!!, csrfToken!!)
                }
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectBody().returnResult().status.value()
        }

        private fun get(uri: String, expectRedirect: Boolean): URI {
            val result = client.get().uri(URI(uri.let { if (it.startsWith("/")) "http://localhost:$localPort$it" else it }))
                .headers { cookie?.let { value -> it.set(HttpHeaders.COOKIE, "$SESSION_COOKIE=$value") } }
                .exchange()
                .expectBody().returnResult()
            if (expectRedirect) assertThat(result.status.is3xxRedirection).isTrue()
            keepCookie(result.responseCookies.getFirst(SESSION_COOKIE)?.value)
            return result.responseHeaders.location!!
        }

        private fun headers(headers: HttpHeaders) {
            headers.set("X-Requested-With", "XMLHttpRequest")
            cookie?.let { headers.set(HttpHeaders.COOKIE, "$SESSION_COOKIE=$it") }
        }

        private fun keepCookie(value: String?) {
            if (value != null) cookie = value
        }

        private fun decode(value: String?) = URLDecoder.decode(value!!, Charsets.UTF_8)
    }
}

private const val SESSION_COOKIE = "JSESSIONID"

fun registerProvider(registry: DynamicPropertyRegistry, provider: FakeOidcProvider) {
    registry.add("spring.security.oauth2.client.provider.test.issuer-uri") { provider.issuer }
    registry.add("spring.security.oauth2.client.registration.test.client-id") { provider.clientId }
    registry.add("spring.security.oauth2.client.registration.test.client-secret") { provider.clientSecret }
    registry.add("spring.security.oauth2.client.registration.test.client-name") { "Test IdP" }
    registry.add("spring.security.oauth2.client.registration.test.scope") { "openid,email" }
}
