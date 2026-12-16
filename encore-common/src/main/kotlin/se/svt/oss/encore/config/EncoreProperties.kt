// SPDX-FileCopyrightText: 2020 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.NestedConfigurationProperty
import java.io.File
import java.time.Duration

@ConfigurationProperties("encore-settings")
data class EncoreProperties(
    /**
     * transcode to local tmp dir before copying to output folder
     */
    val localTemporaryEncode: Boolean = false,
    /**
     * number of work queues and threads
     */
    val concurrency: Int = 2,
    /**
     * time to wait after application start before polling queue
     */
    val pollInitialDelay: Duration = Duration.ofSeconds(10),
    /**
     * time to wait between polls
     */
    val pollDelay: Duration = Duration.ofSeconds(5),
    /**
     * poll only the specified queue
     */
    val pollQueue: Int? = null,
    /**
     * disable polling. could be set on encore-web if all transcoding is to be done by encore-workers
     */
    val pollDisabled: Boolean = false,
    /**
     * should queues with higher prio be poller before the queue assigned to thread or worker
     */
    val pollHigherPrio: Boolean = true,
    /**
     * if true, encore-worker will poll the queue until empty before shutting down, otherwise just poll once
     */
    val workerDrainQueue: Boolean = false,
    /**
     * optional web security settings
     */
    val security: Security = Security(),
    /**
     * web ui settings
     */
    val ui: Ui = Ui(),
    /**
     * open api contact information
     */
    val openApi: OpenApi = OpenApi(),
    /**
     * path to directory shared by encore instances. required for encoding in segments
     */
    val sharedWorkDir: File? = null,
    /**
     * timeout for segmented encode before failing
     */
    val segmentedEncodeTimeout: Duration = Duration.ofMinutes(120),

    @NestedConfigurationProperty
    val encoding: EncodingProperties = EncodingProperties(),
) {
    data class Security(
        val enabled: Boolean = false,
        val users: Map<String, UserConfig> = emptyMap(),
        /**
         * roles for people who sign in to the web ui through an OpenID Connect provider
         * (spring.security.oauth2.client.registration.*)
         */
        val sso: Sso = Sso(),
    )

    data class Sso(
        /**
         * a person whose sign-in matches any of these rules gets the ADMIN role
         */
        val admin: List<ClaimRule> = emptyList(),
        /**
         * a person whose sign-in matches any of these rules gets the USER role
         */
        val user: List<ClaimRule> = emptyList(),
    )

    data class ClaimRule(
        /**
         * registration id of the provider the rule applies to; every provider when not set
         */
        val provider: String? = null,
        /**
         * name of a claim of the signed-in person, such as email, hd, groups or roles; a dotted path
         * such as realm_access.roles reads a nested claim. An email claim matches only when the
         * provider marks it verified (email_verified)
         */
        val claim: String,
        /**
         * the rule matches when the claim, or any element of a list claim, equals one of these
         */
        val values: List<String>,
    )

    data class UserConfig(
        val password: String,
        val role: Role = Role.USER,
    )

    enum class Role { USER, ADMIN }

    data class Ui(
        /**
         * serve the web ui at /ui/ from encore-web
         */
        val enabled: Boolean = true,
        /**
         * let the users in encore-settings.security.users sign in to the web ui with their password.
         * They can still use the api with basic auth when this is off
         */
        val passwordSignIn: Boolean = true,
    )

    data class OpenApi(
        val title: String = "Encore OpenAPI",
        val description: String = "Endpoints for Encore",
        val contactName: String = "",
        val contactUrl: String = "",
        val contactEmail: String = "",
    )
}
