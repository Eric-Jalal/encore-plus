// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.ImportAutoConfiguration
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.info.BuildProperties
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.core.env.Environment
import se.svt.oss.encore.EncoreJacksonComponent
import se.svt.oss.encore.config.EncoreProperties
import se.svt.oss.encore.config.RedisProperties
import se.svt.oss.encore.repository.StringToChannelLayoutConverter
import se.svt.oss.encore.service.profile.ProfileService
import se.svt.oss.encore.service.profile.YamlConfiguration
import se.svt.oss.mediaanalyzer.MediaAnalyzer

/** Set by the doctor command: the application it runs for, such as encore-worker. */
const val DOCTOR_APP_PROPERTY = "encore-doctor.app"

@Configuration(proxyBeanMethods = false)
class DoctorConfiguration {

    @Bean
    fun doctor(
        environment: Environment,
        encoreProperties: EncoreProperties,
        redisProperties: RedisProperties,
        profileService: ProfileService,
        mediaAnalyzer: ObjectProvider<MediaAnalyzer>,
        buildProperties: ObjectProvider<BuildProperties>,
        checkers: ObjectProvider<DoctorChecker>,
    ) = Doctor(
        app = environment.getProperty(DOCTOR_APP_PROPERTY)
            ?: buildProperties.ifAvailable?.let { "${it.artifact} ${it.version}" }
            ?: environment.getProperty("spring.application.name", "encore"),
        encoreProperties = encoreProperties,
        profileService = profileService,
        redis = RedisDoctor(redisProperties),
        mediaAnalyzer = mediaAnalyzer.ifAvailable ?: MediaAnalyzer(),
        checkers = checkers.orderedStream().toList(),
    )
}

/**
 * What the doctor command starts instead of the whole application: Encore's settings, read the same way,
 * and the profile reader, but no web server, no Redis connections and no queue polling. Deliberately not a
 * @Configuration, so the applications' own component scan never picks it up.
 */
@ImportAutoConfiguration(JacksonAutoConfiguration::class)
@EnableConfigurationProperties(EncoreProperties::class, RedisProperties::class)
@Import(
    EncoreJacksonComponent::class,
    StringToChannelLayoutConverter::class,
    YamlConfiguration::class,
    ProfileService::class,
    DoctorConfiguration::class,
)
class DoctorCommandConfiguration
