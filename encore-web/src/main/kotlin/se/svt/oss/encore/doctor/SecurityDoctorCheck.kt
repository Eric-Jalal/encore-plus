// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import se.svt.oss.encore.config.EncoreProperties
import se.svt.oss.encore.doctor.DoctorGroups.SECURITY

private const val REGISTRATIONS = "spring.security.oauth2.client.registration"

/** Who can sign in to encore-web and with what role, read from the settings rather than the running filters. */
@Component
class SecurityDoctorCheck(
    private val encoreProperties: EncoreProperties,
    private val environment: Environment,
) : DoctorChecker {

    override fun check(): List<DoctorCheck> {
        val security = encoreProperties.security
        if (!security.enabled) {
            return listOf(
                warn(
                    SECURITY,
                    "access",
                    "open: anyone who can reach Encore can create and cancel jobs",
                    "Set encore-settings.security.enabled: true, then add users or sign-in through your identity provider.",
                ),
            )
        }
        val users = security.users
        val admins = users.count { it.value.role == EncoreProperties.Role.ADMIN }
        val providers = Binder.get(environment)
            .bind(REGISTRATIONS, Bindable.mapOf(String::class.java, Map::class.java))
            .map { it.keys.sorted() }
            .orElse(null) ?: emptyList()
        val ways = listOfNotNull(
            users.takeIf { it.isNotEmpty() }?.let { "${it.size} user${if (it.size == 1) "" else "s"} ($admins admin${if (admins == 1) "" else "s"})" },
            providers.takeIf { it.isNotEmpty() }?.let { "sign-in through ${it.joinToString(", ")}" },
        )
        if (ways.isEmpty()) {
            return listOf(
                fail(
                    SECURITY,
                    "access",
                    "on, but there are no users and no sign-in provider, so no one can sign in",
                    "Add encore-settings.security.users, or an OpenID Connect provider under $REGISTRATIONS.",
                ),
            )
        }
        val checks = mutableListOf(ok(SECURITY, "access", "on: ${ways.joinToString(", ")}"))
        val sso = security.sso
        if (providers.isNotEmpty() && sso.admin.isEmpty() && sso.user.isEmpty()) {
            checks += warn(
                SECURITY,
                "roles",
                "people who sign in through ${providers.joinToString(", ")} get no role",
                "Add rules under encore-settings.security.sso.admin and .user, for example on email or groups.",
            )
        } else if (admins == 0 && sso.admin.isEmpty()) {
            checks += warn(
                SECURITY,
                "roles",
                "no one gets the Admin role, so no one can create or cancel jobs",
                "Give a user role: ADMIN, or add a rule under encore-settings.security.sso.admin.",
            )
        }
        return checks
    }
}
