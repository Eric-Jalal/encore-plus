// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class HashPasswordTest {

    @Test
    fun `prints a hash that Encore's password check accepts`() {
        val buffer = ByteArrayOutputStream()

        val code = hashPassword(read = { "correct horse" }, out = PrintStream(buffer, true))

        val hash = buffer.toString().trim()
        assertThat(code).isZero()
        assertThat(hash).startsWith("{bcrypt}\$2a\$10\$")
        // The same delegating encoder Encore builds in SecurityConfiguration.
        val encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder()
        assertThat(encoder.matches("correct horse", hash)).isTrue()
        assertThat(encoder.matches("wrong horse", hash)).isFalse()
    }

    @Test
    fun `refuses an empty password`() {
        val buffer = ByteArrayOutputStream()

        assertThat(hashPassword(read = { "" }, out = PrintStream(buffer, true))).isEqualTo(1)
        assertThat(hashPassword(read = { null }, out = PrintStream(buffer, true))).isEqualTo(1)
        assertThat(buffer.toString()).isEmpty()
    }
}
