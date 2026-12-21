// SPDX-FileCopyrightText: 2020 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

@file:Suppress("DEPRECATION")

package se.svt.oss.encore

import io.github.oshai.kotlinlogging.KotlinLogging
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.security.access.hierarchicalroles.RoleHierarchy
import org.springframework.security.access.hierarchicalroles.RoleHierarchyImpl
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.core.userdetails.User
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.NoOpPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.provisioning.InMemoryUserDetailsManager
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.security.web.authentication.AuthenticationSuccessHandler
import org.springframework.security.web.authentication.HttpStatusEntryPoint
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter
import org.springframework.security.web.header.writers.StaticHeadersWriter
import org.springframework.security.web.savedrequest.NullRequestCache
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher
import org.springframework.security.web.util.matcher.RequestMatcher
import se.svt.oss.encore.config.EncoreProperties
import se.svt.oss.encore.doctor.DOCTOR_PATH
import se.svt.oss.encore.sso.SsoUserService
import se.svt.oss.encore.ui.UI_PATH
import se.svt.oss.encore.ui.UI_SIGN_IN_PATH
import se.svt.oss.encore.ui.UI_SIGN_OUT_PATH

private val log = KotlinLogging.logger { }

private const val ROLE_USER = "USER"
private const val ROLE_ADMIN = "ADMIN"
private const val ROLE_HIERARCHY = "ROLE_ADMIN > ROLE_USER"
private const val BASIC_REALM = "Realm"
private val SAFE_METHODS = setOf("GET", "HEAD", "OPTIONS", "TRACE")

// The ui is static files from this server; it reads and writes only through the same-origin api.
private const val UI_CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; " +
    "img-src 'self' data:; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'"

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration(
    private val encoreProperties: EncoreProperties,
    private val clientRegistrations: ObjectProvider<ClientRegistrationRepository>,
) {

    @Bean
    fun passwordEncoder(): PasswordEncoder {
        val encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()
        (encoder as? DelegatingPasswordEncoder)
            ?.setDefaultPasswordEncoderForMatches(NoOpPasswordEncoder.getInstance())
        return encoder
    }

    @Bean
    fun roleHierarchy(): RoleHierarchy =
        RoleHierarchyImpl.fromHierarchy(ROLE_HIERARCHY)

    @Bean
    fun users(): UserDetailsService {
        if (!encoreProperties.security.enabled) {
            return InMemoryUserDetailsManager()
        }
        require(encoreProperties.security.users.isNotEmpty() || clientRegistrations.ifAvailable != null) {
            "Security is enabled but no users or sign-in providers are configured"
        }
        val users = encoreProperties.security.users.map { (username, config) ->
            User.builder()
                .username(username)
                .password(config.password)
                .roles(config.role.name)
                .build()
        }
        return InMemoryUserDetailsManager(users)
    }

    @Bean
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        val uiEnabled = encoreProperties.ui.enabled
        http {
            headers {
                httpStrictTransportSecurity { }
                if (uiEnabled) {
                    addHeaderWriter(
                        DelegatingRequestMatcherHeaderWriter(
                            PathPatternRequestMatcher.pathPattern("$UI_PATH**"),
                            StaticHeadersWriter("Content-Security-Policy", UI_CONTENT_SECURITY_POLICY),
                        ),
                    )
                }
            }
            if (encoreProperties.security.enabled) {
                authorizeHttpRequests {
                    authorize(EndpointRequest.to(HealthEndpoint::class.java), permitAll)
                    authorize("/swagger-ui/**", permitAll)
                    authorize("/v3/api-docs/**", permitAll)
                    if (uiEnabled) {
                        // The ui's files and its session endpoint; every job and queue call below still needs a role.
                        authorize(HttpMethod.GET, "/", permitAll)
                        authorize(HttpMethod.GET, "/ui", permitAll)
                        authorize(HttpMethod.GET, "$UI_PATH**", permitAll)
                    }
                    authorize(HttpMethod.GET, "/encoreJobs/**", hasRole(ROLE_USER))
                    authorize(HttpMethod.GET, "/queue", hasRole(ROLE_USER))
                    authorize(HttpMethod.GET, "/queueCount", hasRole(ROLE_USER))
                    authorize(HttpMethod.POST, "/encoreJobs", hasRole(ROLE_ADMIN))
                    authorize(HttpMethod.POST, "/encoreJobs/*/cancel", hasRole(ROLE_ADMIN))
                    authorize(HttpMethod.GET, DOCTOR_PATH, hasRole(ROLE_ADMIN))
                    authorize(anyRequest, denyAll)
                }
                httpBasic { authenticationEntryPoint = apiEntryPoint() }
                exceptionHandling { authenticationEntryPoint = apiEntryPoint() }
                // Nothing replays a request after sign-in (the ui keeps its own place), so a refused api
                // call never needs a session to remember it in.
                requestCache { requestCache = NullRequestCache() }
                if (uiEnabled && passwordSignIn()) {
                    // People sign in once in the ui and keep a session cookie; api clients send basic auth as before.
                    formLogin {
                        loginPage = UI_PATH
                        loginProcessingUrl = UI_SIGN_IN_PATH
                        authenticationSuccessHandler = AuthenticationSuccessHandler { _, response, _ ->
                            response.status = HttpServletResponse.SC_NO_CONTENT
                        }
                        authenticationFailureHandler = AuthenticationFailureHandler { _, response, _ ->
                            response.status = HttpServletResponse.SC_UNAUTHORIZED
                        }
                    }
                }
                val providers = clientRegistrations.ifAvailable
                if (uiEnabled && providers != null) {
                    // Sign-in through the organization's own OpenID Connect provider: Google, Microsoft Entra ID,
                    // Okta, Keycloak and others, configured with spring.security.oauth2.client.*
                    oauth2Login {
                        clientRegistrationRepository = providers
                        loginPage = UI_PATH
                        defaultSuccessUrl(UI_PATH, true)
                        authenticationFailureHandler = ssoFailureHandler()
                        userInfoEndpoint { oidcUserService = SsoUserService(encoreProperties.security.sso) }
                    }
                }
                if (uiEnabled) {
                    logout {
                        logoutUrl = UI_SIGN_OUT_PATH
                        logoutSuccessHandler = HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)
                    }
                    csrf { requireCsrfProtectionMatcher = browserSessionWrite() }
                } else {
                    csrf { disable() }
                }
            } else {
                authorizeHttpRequests {
                    authorize(anyRequest, permitAll)
                }
                csrf { disable() }
            }
        }
        return http.build()
    }

    private fun passwordSignIn() = encoreProperties.ui.passwordSignIn && encoreProperties.security.users.isNotEmpty()

    /** A failed provider sign-in is logged for whoever runs Encore, and the ui says that it failed. */
    private fun ssoFailureHandler(): AuthenticationFailureHandler {
        val redirect = SimpleUrlAuthenticationFailureHandler("$UI_PATH?sign-in-error")
        return AuthenticationFailureHandler { request, response, exception ->
            log.warn { "Sign-in through a provider failed: ${exception.message}" }
            redirect.onAuthenticationFailure(request, response, exception)
        }
    }

    /**
     * Unauthenticated api calls get a basic auth challenge, as before. The ui marks its calls as
     * XMLHttpRequest and gets a bare 401, so the browser shows the ui's sign-in instead of its own dialog.
     */
    private fun apiEntryPoint(): AuthenticationEntryPoint {
        val basic = BasicAuthenticationEntryPoint().apply { setRealmName(BASIC_REALM) }
        val bare = HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)
        return AuthenticationEntryPoint { request, response, exception ->
            if (request.getHeader("X-Requested-With") == "XMLHttpRequest") {
                bare.commence(request, response, exception)
            } else {
                basic.commence(request, response, exception)
            }
        }
    }

    /**
     * A write needs a CSRF token when a browser session could carry it: any request that has a session
     * cookie, and always sign-in and sign-out. Requests with an Authorization header are api clients;
     * a forged cross-site request cannot set that header. Requests without either are anonymous and
     * still get the usual 401 challenge, so clients that answer a challenge keep working.
     */
    private fun browserSessionWrite(): RequestMatcher {
        val signInOrOut = listOf(
            PathPatternRequestMatcher.pathPattern(UI_SIGN_IN_PATH),
            PathPatternRequestMatcher.pathPattern(UI_SIGN_OUT_PATH),
        )
        return RequestMatcher { request ->
            request.method !in SAFE_METHODS &&
                request.getHeader(HttpHeaders.AUTHORIZATION) == null &&
                (request.requestedSessionId != null || signInOrOut.any { it.matches(request) })
        }
    }
}
