// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.sso

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Date

/**
 * A minimal OpenID Connect provider for tests: discovery, signing keys and a token endpoint that
 * issues a signed ID token with the claims the test sets. It does not check the code it is given.
 */
class FakeOidcProvider : AutoCloseable {
    val clientId = "encore-test"
    val clientSecret = "test-secret"

    private val key: RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()
    private val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)

    val issuer: String
        get() = "http://localhost:${server.address.port}/issuer"

    /** Claims of the next ID token, besides issuer, audience, times and nonce. */
    @Volatile
    var claims: Map<String, Any> = emptyMap()

    /** The nonce from the authorization request, which the ID token must repeat. */
    @Volatile
    var nonce: String? = null

    /** The key the next ID token is signed with; any other key than the published one makes it invalid. */
    @Volatile
    var signingKey: RSAKey = key

    init {
        server.createContext("/issuer/.well-known/openid-configuration") { respond(it, discovery()) }
        server.createContext("/issuer/jwks") { respond(it, JWKSet(key.toPublicJWK()).toString()) }
        server.createContext("/issuer/token") { respond(it, tokenResponse()) }
        server.start()
    }

    fun otherKey(): RSAKey = RSAKeyGenerator(2048).keyID("test-key").generate()

    fun reset() {
        claims = emptyMap()
        nonce = null
        signingKey = key
    }

    private fun discovery() = """
        {
          "issuer": "$issuer",
          "authorization_endpoint": "$issuer/authorize",
          "token_endpoint": "$issuer/token",
          "jwks_uri": "$issuer/jwks",
          "response_types_supported": ["code"],
          "subject_types_supported": ["public"],
          "id_token_signing_alg_values_supported": ["RS256"],
          "scopes_supported": ["openid", "email"],
          "token_endpoint_auth_methods_supported": ["client_secret_basic"]
        }
    """.trimIndent()

    private fun tokenResponse(): String {
        val now = Instant.now()
        val idToken = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(clientId)
            .subject(claims["sub"]?.toString() ?: "subject-1")
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .claim("nonce", nonce)
            // Qualified: inside apply, a bare `claims` would be the builder's own.
            .apply { this@FakeOidcProvider.claims.forEach { (name, value) -> claim(name, value) } }
            .build()
        val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).build(), idToken)
        jwt.sign(RSASSASigner(signingKey))
        return """{"access_token":"access-token","token_type":"Bearer","expires_in":300,""" +
            """"scope":"openid email","id_token":"${jwt.serialize()}"}"""
    }

    private fun respond(exchange: HttpExchange, body: String) {
        val bytes = body.toByteArray()
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    override fun close() = server.stop(0)
}
