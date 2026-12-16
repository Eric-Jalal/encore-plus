// SPDX-FileCopyrightText: 2026 Sveriges Television AB
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.ui

import org.springframework.aot.hint.RuntimeHints
import org.springframework.aot.hint.RuntimeHintsRegistrar
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.ImportRuntimeHints
import org.springframework.http.CacheControl
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

const val UI_PATH = "/ui/"
const val UI_SESSION_PATH = "/ui/session"
const val UI_SIGN_IN_PATH = "/ui/sign-in"
const val UI_SIGN_OUT_PATH = "/ui/sign-out"
const val UI_ENABLED_PROPERTY = "encore-settings.ui.enabled"

/**
 * Serves the web ui: plain html, css and javascript modules from classpath:/ui/, with no build step
 * and no third-party code. Everything it shows comes from the same api that clients use.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(UI_ENABLED_PROPERTY, matchIfMissing = true)
@ImportRuntimeHints(UiConfiguration.UiResources::class)
class UiConfiguration : WebMvcConfigurer {

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        // No file names carry a version, so browsers revalidate every file; unchanged ones answer 304.
        registry.addResourceHandler("$UI_PATH**")
            .addResourceLocations("classpath:/ui/")
            .setCacheControl(CacheControl.noCache())
    }

    override fun addViewControllers(registry: ViewControllerRegistry) {
        registry.addRedirectViewController("/", UI_PATH)
        registry.addRedirectViewController("/ui", UI_PATH)
        registry.addViewController(UI_PATH).setViewName("forward:${UI_PATH}index.html")
    }

    class UiResources : RuntimeHintsRegistrar {
        override fun registerHints(hints: RuntimeHints, classLoader: ClassLoader?) {
            hints.resources().registerPattern("ui/**")
        }
    }
}
