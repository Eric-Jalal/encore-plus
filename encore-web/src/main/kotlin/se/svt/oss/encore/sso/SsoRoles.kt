// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.sso

import se.svt.oss.encore.config.EncoreProperties.ClaimRule
import se.svt.oss.encore.config.EncoreProperties.Role
import se.svt.oss.encore.config.EncoreProperties.Sso

private const val EMAIL = "email"
private const val EMAIL_VERIFIED = "email_verified"

/**
 * The Encore roles of a person signed in through [provider], from the claims the provider vouched for.
 * Nobody gets a role unless a configured rule grants it.
 */
fun ssoRoles(sso: Sso, provider: String, claims: Map<String, Any?>): Set<Role> = buildSet {
    if (sso.admin.any { it.matches(provider, claims) }) add(Role.ADMIN)
    if (sso.user.any { it.matches(provider, claims) }) add(Role.USER)
}

/** True when the provider states that the person's email address belongs to them. */
fun emailVerified(claims: Map<String, Any?>): Boolean =
    when (val verified = claims[EMAIL_VERIFIED]) {
        is Boolean -> verified
        is String -> verified.equals("true", ignoreCase = true)
        else -> false
    }

internal fun ClaimRule.matches(provider: String, claims: Map<String, Any?>): Boolean {
    if (this.provider != null && this.provider != provider) return false
    // An unverified address can be anyone's, so it never grants a role.
    if (claim == EMAIL && !emailVerified(claims)) return false
    val actual = valuesOf(claimValue(claims, claim))
    return if (claim == EMAIL) {
        actual.any { a -> values.any { it.equals(a, ignoreCase = true) } }
    } else {
        actual.any { it in values }
    }
}

/** A claim by its exact name, or else by a dotted path into nested claims, such as realm_access.roles. */
internal fun claimValue(claims: Map<String, Any?>, name: String): Any? =
    if (claims.containsKey(name)) {
        claims[name]
    } else {
        name.split('.').fold(claims as Any?) { node, key -> (node as? Map<*, *>)?.get(key) }
    }

private fun valuesOf(value: Any?): List<String> = when (value) {
    null -> emptyList()
    is Collection<*> -> value.mapNotNull { it?.toString() }
    is Array<*> -> value.mapNotNull { it?.toString() }
    else -> listOf(value.toString())
}
