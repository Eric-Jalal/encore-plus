// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.io.PrintStream

const val HASH_PASSWORD_COMMAND = "hash-password"

/**
 * `java -jar encore-web.jar hash-password`: reads a password, hidden when typed at a terminal and
 * otherwise the first line of stdin, and prints it as the `{bcrypt}` hash that
 * encore-settings.security.users.<name>.password accepts. Starts nothing else.
 */
fun hashPassword(read: () -> String? = ::readPassword, out: PrintStream = System.out): Int {
    val password = read()
    if (password.isNullOrEmpty()) {
        System.err.println("No password given.")
        return 1
    }
    out.println("{bcrypt}" + BCryptPasswordEncoder().encode(password))
    return 0
}

private fun readPassword(): String? = System.console()
    ?.takeIf { it.isTerminal }
    ?.readPassword("Password: ")
    ?.let { String(it) }
    ?: readlnOrNull()
