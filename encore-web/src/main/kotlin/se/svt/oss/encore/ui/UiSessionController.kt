// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.ui

import io.swagger.v3.oas.annotations.Operation
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.http.MediaType
import org.springframework.security.access.hierarchicalroles.RoleHierarchy
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.core.Authentication
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import se.svt.oss.encore.config.EncoreProperties

/**
 * Tells the ui who is signed in, what they may do and how to sign in. It is public: signed out,
 * it shows only the ways to sign in.
 */
@RestController
@ConditionalOnBooleanProperty(UI_ENABLED_PROPERTY, matchIfMissing = true)
class UiSessionController(
    private val encoreProperties: EncoreProperties,
    private val roleHierarchy: RoleHierarchy,
    private val clientRegistrations: ObjectProvider<ClientRegistrationRepository>,
) {

    @Operation(hidden = true)
    @GetMapping(UI_SESSION_PATH, produces = [MediaType.APPLICATION_JSON_VALUE])
    fun session(authentication: Authentication?, csrfToken: CsrfToken?): UiSession {
        val security = encoreProperties.security
        if (!security.enabled) {
            return UiSession(
                securityEnabled = false,
                signedIn = false,
                username = null,
                roles = ALL_ROLES,
                signIn = SignInOptions(password = false, providers = emptyList()),
                csrf = null,
            )
        }
        val signedIn = authentication != null &&
            authentication.isAuthenticated &&
            authentication !is AnonymousAuthenticationToken
        return UiSession(
            securityEnabled = true,
            signedIn = signedIn,
            username = authentication?.name?.takeIf { signedIn },
            roles = if (signedIn) rolesOf(authentication) else emptyList(),
            signIn = SignInOptions(
                password = encoreProperties.ui.passwordSignIn && security.users.isNotEmpty(),
                providers = providers(),
            ),
            // Reading the token here also stores it in the session, ready for the next write.
            csrf = csrfToken?.let { Csrf(headerName = it.headerName, token = it.token) },
        )
    }

    // The providers configured under spring.security.oauth2.client.registration, for the sign-in buttons.
    private fun providers(): List<SignInProvider> =
        (clientRegistrations.ifAvailable as? Iterable<*>)?.toList().orEmpty()
            .filterIsInstance<ClientRegistration>()
            .filter { it.authorizationGrantType == AuthorizationGrantType.AUTHORIZATION_CODE }
            .map { SignInProvider(id = it.registrationId, name = it.clientName) }
            .sortedBy { it.name.lowercase() }

    private fun rolesOf(authentication: Authentication): List<String> =
        roleHierarchy.getReachableGrantedAuthorities(authentication.authorities)
            .mapNotNull { it.authority?.removePrefix("ROLE_") }
            .filter { it in ALL_ROLES }
            .distinct()
            .sortedBy { ALL_ROLES.indexOf(it) }

    private companion object {
        val ALL_ROLES = EncoreProperties.Role.entries.map { it.name }.reversed()
    }
}

data class UiSession(
    val securityEnabled: Boolean,
    val signedIn: Boolean,
    val username: String?,
    val roles: List<String>,
    val signIn: SignInOptions,
    val csrf: Csrf?,
)

data class SignInOptions(
    val password: Boolean,
    val providers: List<SignInProvider>,
)

data class SignInProvider(
    val id: String,
    val name: String,
)

data class Csrf(
    val headerName: String,
    val token: String,
)
