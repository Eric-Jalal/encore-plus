// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.sso

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import se.svt.oss.encore.config.EncoreProperties.ClaimRule
import se.svt.oss.encore.config.EncoreProperties.Role
import se.svt.oss.encore.config.EncoreProperties.Sso

class SsoRolesTest {

    private val verifiedAlice = mapOf("email" to "Alice@Example.com", "email_verified" to true)

    @Test
    fun `verified email grants the role, ignoring case`() {
        val sso = Sso(admin = listOf(ClaimRule(claim = "email", values = listOf("alice@example.com"))))

        assertThat(ssoRoles(sso, "google", verifiedAlice)).containsExactly(Role.ADMIN)
    }

    @Test
    fun `unverified or unmarked email grants nothing`() {
        val sso = Sso(admin = listOf(ClaimRule(claim = "email", values = listOf("alice@example.com"))))

        assertThat(ssoRoles(sso, "google", mapOf("email" to "alice@example.com", "email_verified" to false))).isEmpty()
        assertThat(ssoRoles(sso, "entra", mapOf("email" to "alice@example.com"))).isEmpty()
    }

    @Test
    fun `email_verified sent as a string counts`() {
        val sso = Sso(user = listOf(ClaimRule(claim = "email", values = listOf("alice@example.com"))))

        assertThat(ssoRoles(sso, "okta", mapOf("email" to "alice@example.com", "email_verified" to "true")))
            .containsExactly(Role.USER)
    }

    @Test
    fun `any element of a list claim matches`() {
        val sso = Sso(user = listOf(ClaimRule(claim = "groups", values = listOf("encore-viewers"))))

        assertThat(ssoRoles(sso, "okta", mapOf("groups" to listOf("staff", "encore-viewers")))).containsExactly(Role.USER)
        assertThat(ssoRoles(sso, "okta", mapOf("groups" to listOf("staff")))).isEmpty()
    }

    @Test
    fun `values other than email match exactly`() {
        val sso = Sso(user = listOf(ClaimRule(claim = "hd", values = listOf("example.com"))))

        assertThat(ssoRoles(sso, "google", mapOf("hd" to "example.com"))).containsExactly(Role.USER)
        assertThat(ssoRoles(sso, "google", mapOf("hd" to "Example.com"))).isEmpty()
        assertThat(ssoRoles(sso, "google", mapOf("hd" to "example.com.evil.test"))).isEmpty()
    }

    @Test
    fun `a rule pinned to a provider ignores other providers`() {
        val sso = Sso(user = listOf(ClaimRule(provider = "entra", claim = "groups", values = listOf("g1"))))

        assertThat(ssoRoles(sso, "entra", mapOf("groups" to listOf("g1")))).containsExactly(Role.USER)
        assertThat(ssoRoles(sso, "keycloak", mapOf("groups" to listOf("g1")))).isEmpty()
    }

    @Test
    fun `dotted path reads a nested claim`() {
        val sso = Sso(admin = listOf(ClaimRule(claim = "realm_access.roles", values = listOf("encore-admin"))))

        assertThat(ssoRoles(sso, "keycloak", mapOf("realm_access" to mapOf("roles" to listOf("encore-admin")))))
            .containsExactly(Role.ADMIN)
    }

    @Test
    fun `a claim whose name has dots is read by its full name first`() {
        val name = "https://example.com/roles"
        val sso = Sso(admin = listOf(ClaimRule(claim = name, values = listOf("encore-admin"))))

        assertThat(ssoRoles(sso, "auth0", mapOf(name to listOf("encore-admin")))).containsExactly(Role.ADMIN)
    }

    @Test
    fun `both roles when both rules match, none without rules`() {
        val sso = Sso(
            admin = listOf(ClaimRule(claim = "email", values = listOf("alice@example.com"))),
            user = listOf(ClaimRule(claim = "hd", values = listOf("example.com"))),
        )

        assertThat(ssoRoles(sso, "google", verifiedAlice + ("hd" to "example.com")))
            .containsExactlyInAnyOrder(Role.ADMIN, Role.USER)
        assertThat(ssoRoles(Sso(), "google", verifiedAlice + ("hd" to "example.com"))).isEmpty()
    }
}
