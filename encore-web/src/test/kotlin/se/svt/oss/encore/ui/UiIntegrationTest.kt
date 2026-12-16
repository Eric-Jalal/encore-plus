// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.ui

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.reactive.server.WebTestClient
import se.svt.oss.encore.RedisExtension
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URLEncoder

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["encore-settings.security.enabled=true"],
)
@ActiveProfiles("test")
@ExtendWith(RedisExtension::class)
@DirtiesContext
class UiIntegrationTest {

    @LocalServerPort
    var localPort = 0

    lateinit var client: WebTestClient

    private val jsonMapper = JsonMapper.builder().build()

    private val job = """
        {"profile":"program","baseName":"ui_test","outputFolder":"/tmp/ui","inputs":[{"type":"AudioVideo","uri":"/in/file.mp4"}]}
    """.trimIndent()

    class Reply(val status: Int, val headers: HttpHeaders, val body: ByteArray?)

    /** A browser: keeps the session cookie and the CSRF token the ui got from /ui/session. */
    inner class Browser {
        var cookie: String? = null
        var csrfHeader: String? = null
        var csrfToken: String? = null

        fun session(): JsonNode {
            val reply = send(client.get().uri(UI_SESSION_PATH), withCsrf = false)
            assertThat(reply.status).isEqualTo(200)
            val body = jsonMapper.readTree(reply.body)
            csrfHeader = body.path("csrf").path("headerName").asString(null)
            csrfToken = body.path("csrf").path("token").asString(null)
            return body
        }

        fun signIn(username: String, password: String, withCsrf: Boolean = true): Reply {
            val form = "username=${encode(username)}&password=${encode(password)}"
            return send(
                client.post().uri(UI_SIGN_IN_PATH).contentType(MediaType.APPLICATION_FORM_URLENCODED).bodyValue(form),
                withCsrf,
            )
        }

        fun get(path: String): Reply = send(client.get().uri(path), withCsrf = false)

        fun post(path: String, body: String = "", withCsrf: Boolean = true): Reply =
            send(client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body), withCsrf)

        private fun send(request: WebTestClient.RequestHeadersSpec<*>, withCsrf: Boolean): Reply {
            val result = request
                .headers { headers ->
                    headers.set("X-Requested-With", "XMLHttpRequest")
                    cookie?.let { headers.set(HttpHeaders.COOKIE, "$SESSION_COOKIE=$it") }
                    if (withCsrf && csrfHeader != null && csrfToken != null) headers.set(csrfHeader!!, csrfToken!!)
                }
                .exchange()
                .expectBody().returnResult()
            result.responseCookies.getFirst(SESSION_COOKIE)?.let { cookie = it.value }
            return Reply(result.status.value(), result.responseHeaders, result.responseBody)
        }
    }

    @BeforeEach
    fun setUp() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:$localPort").build()
    }

    @Test
    fun `ui page is served with a strict content security policy`() {
        client.get().uri(UI_PATH)
            .exchange()
            .expectStatus().isOk
            .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_HTML)
            .expectHeader().value("Content-Security-Policy") {
                assertThat(it).contains("default-src 'none'", "script-src 'self'", "frame-ancestors 'none'")
            }
            .expectBody(String::class.java).value {
                assertThat(it).contains("""<script type="module" src="js/main.js"></script>""")
            }
    }

    @Test
    fun `ui modules are served as javascript`() {
        for (path in listOf("main.js", "api.js", "dom.js", "format.js", "views/jobs.js", "views/job.js", "views/new-job.js", "views/queue.js", "views/sign-in.js", "views/parts.js")) {
            client.get().uri("${UI_PATH}js/$path")
                .exchange()
                .expectStatus().isOk
                .expectHeader().value(HttpHeaders.CONTENT_TYPE) { assertThat(it).contains("javascript") }
        }
    }

    @Test
    fun `root and bare ui path redirect to the ui`() {
        for (path in listOf("/", "/ui")) {
            client.get().uri(path)
                .exchange()
                .expectStatus().is3xxRedirection
                .expectHeader().value(HttpHeaders.LOCATION) { assertThat(it).endsWith(UI_PATH) }
        }
    }

    @Test
    fun `signed out session offers password sign-in and a csrf token`() {
        val session = Browser().session()

        assertThat(session.path("securityEnabled").asBoolean()).isTrue()
        assertThat(session.path("signedIn").asBoolean()).isFalse()
        assertThat(session.path("roles").size()).isZero()
        assertThat(session.path("signIn").path("password").asBoolean()).isTrue()
        assertThat(session.path("csrf").path("token").asString()).isNotBlank()
    }

    @Test
    fun `admin signs in, creates a job and signs out`() {
        val browser = Browser()
        browser.session()

        assertThat(browser.signIn("admin", "apw").status).isEqualTo(204)
        val session = browser.session()
        assertThat(session.path("signedIn").asBoolean()).isTrue()
        assertThat(session.path("username").asString()).isEqualTo("admin")
        assertThat(strings(session.path("roles"))).containsExactly("ADMIN", "USER")

        assertThat(browser.get("/encoreJobs").status).isEqualTo(200)
        assertThat(browser.post("/encoreJobs", job).status).isEqualTo(201)

        assertThat(browser.post(UI_SIGN_OUT_PATH).status).isEqualTo(204)
        val afterSignOut = browser.get("/encoreJobs")
        assertThat(afterSignOut.status).isEqualTo(401)
        assertThat(afterSignOut.headers.getFirst(HttpHeaders.WWW_AUTHENTICATE)).isNull()
    }

    @Test
    fun `a write through a browser session needs the csrf token`() {
        val browser = Browser()
        browser.session()
        assertThat(browser.signIn("admin", "apw").status).isEqualTo(204)
        browser.session()

        assertThat(browser.post("/encoreJobs", job, withCsrf = false).status).isEqualTo(403)
    }

    @Test
    fun `sign-in needs the csrf token`() {
        val browser = Browser()
        browser.session()

        // Refused with 403, which reaches anonymous callers as 401: Spring renders it through /error, and
        // /error is not open to them. Either way no session is signed in.
        assertThat(browser.signIn("admin", "apw", withCsrf = false).status).isIn(401, 403)
        assertThat(browser.session().path("signedIn").asBoolean()).isFalse()
    }

    @Test
    fun `wrong password is refused`() {
        val browser = Browser()
        browser.session()

        assertThat(browser.signIn("admin", "wrong").status).isEqualTo(401)
        assertThat(browser.session().path("signedIn").asBoolean()).isFalse()
    }

    @Test
    fun `user role may read but not create jobs`() {
        val browser = Browser()
        browser.session()
        assertThat(browser.signIn("user", "upw").status).isEqualTo(204)

        assertThat(strings(browser.session().path("roles"))).containsExactly("USER")
        assertThat(browser.get("/encoreJobs").status).isEqualTo(200)
        assertThat(browser.post("/encoreJobs", job).status).isEqualTo(403)
    }

    @Test
    fun `api clients without credentials still get a basic auth challenge`() {
        client.post().uri("/encoreJobs")
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(job)
            .exchange()
            .expectStatus().isUnauthorized
            .expectHeader().value(HttpHeaders.WWW_AUTHENTICATE) { assertThat(it).startsWith("Basic") }
    }

    @Test
    fun `api calls never start a session`() {
        for (credentials in listOf(null, "admin" to "apw")) {
            client.get().uri("/encoreJobs")
                .headers { headers -> credentials?.let { headers.setBasicAuth(it.first, it.second) } }
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_HTML)
                .exchange()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
        }
    }

    @Test
    fun `api clients with basic auth need no csrf token, even with a session cookie`() {
        val browser = Browser()
        browser.session()

        client.post().uri("/encoreJobs")
            .headers {
                it.setBasicAuth("admin", "apw")
                it.set(HttpHeaders.COOKIE, "$SESSION_COOKIE=${browser.cookie}")
            }
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(job)
            .exchange()
            .expectStatus().isCreated
    }

    private fun strings(node: JsonNode): List<String> = (0 until node.size()).map { node.get(it).asString() }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    private companion object {
        const val SESSION_COOKIE = "JSESSIONID"
    }
}
