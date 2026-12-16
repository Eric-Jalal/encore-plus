// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.sso

import io.github.oshai.kotlinlogging.KotlinLogging
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames
import org.springframework.security.oauth2.core.oidc.StandardClaimNames
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import se.svt.oss.encore.config.EncoreProperties.Sso

private val log = KotlinLogging.logger { }

/**
 * Loads a person signed in through an OpenID Connect provider, after Spring has checked the provider's
 * signed ID token, and gives them the Encore roles the configured rules grant, and no others.
 */
class SsoUserService(
    private val sso: Sso,
    private val delegate: OAuth2UserService<OidcUserRequest, OidcUser> = OidcUserService(),
) : OAuth2UserService<OidcUserRequest, OidcUser> {

    override fun loadUser(userRequest: OidcUserRequest): OidcUser {
        val user = checkNotNull(delegate.loadUser(userRequest)) { "The provider returned no user" }
        val provider = userRequest.clientRegistration.registrationId
        val roles = ssoRoles(sso, provider, user.claims)
        val nameClaim = nameClaim(user.claims)
        log.info {
            "Signed in through $provider: ${user.claims[nameClaim]}, roles=${roles.ifEmpty { "none" }}"
        }
        return DefaultOidcUser(
            roles.map { SimpleGrantedAuthority("ROLE_${it.name}") },
            user.idToken,
            user.userInfo,
            nameClaim,
        )
    }

    // The name in logs and in the ui: a verified email address, else the provider's username, else its id.
    private fun nameClaim(claims: Map<String, Any?>): String = when {
        claims[StandardClaimNames.EMAIL] != null && emailVerified(claims) -> StandardClaimNames.EMAIL
        claims[StandardClaimNames.PREFERRED_USERNAME] != null -> StandardClaimNames.PREFERRED_USERNAME
        else -> IdTokenClaimNames.SUB
    }
}
