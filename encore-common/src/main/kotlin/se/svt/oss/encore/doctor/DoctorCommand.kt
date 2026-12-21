// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import org.springframework.boot.Banner
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.context.properties.bind.BindException
import org.springframework.core.NativeDetector
import se.svt.oss.mediaanalyzer.MediaAnalyzer
import tools.jackson.databind.json.JsonMapper
import java.io.PrintStream

const val DOCTOR_COMMAND = "doctor"
private const val JSON_FLAG = "--json"

/**
 * Netty's native transports make the JVM warn about restricted methods, which the doctor's one short Redis
 * connection does not need, and kotlin-logging announces itself on stdout.
 */
private val QUIET = mapOf(
    "io.netty.transport.noNative" to "true",
    "io.lettuce.core.epoll" to "false",
    "io.lettuce.core.iouring" to "false",
    "io.lettuce.core.kqueue" to "false",
    "kotlin-logging.logStartupMessage" to "false",
)

/** Exit codes: nothing wrong or only warnings, problems found, the doctor could not run. */
const val DOCTOR_OK = 0
const val DOCTOR_PROBLEMS = 1
const val DOCTOR_UNAVAILABLE = 2

/**
 * `java -jar encore-web.jar doctor [--json] [--name=value ...]`: checks this machine with the settings the
 * application would read (application.yml, ./config, environment variables, the same --name=value
 * arguments), prints the report and returns the exit code.
 */
fun runDoctor(app: String, args: Array<String>, vararg extraSources: Class<*>, out: PrintStream = System.out): Int {
    if (NativeDetector.inNativeImage()) {
        System.err.println("The doctor runs from the jar: java -jar $app.jar doctor. A running encore-web also answers GET /doctor.")
        return DOCTOR_UNAVAILABLE
    }
    val springArgs = args.filter { it != DOCTOR_COMMAND && it != JSON_FLAG }.toTypedArray()
    QUIET.forEach { (name, value) -> if (System.getProperty(name) == null) System.setProperty(name, value) }
    // Only the report goes to stdout, so that --json can be piped; whatever else prints goes to stderr.
    val stdout = System.out
    System.setOut(System.err)
    val report = try {
        check(app, springArgs, extraSources)
    } finally {
        System.setOut(stdout)
    }
    if (JSON_FLAG in args) {
        out.println(JsonMapper.builder().build().writeValueAsString(report))
    } else {
        out.print(report.toText(color = out === stdout && System.console()?.isTerminal == true && System.getenv("NO_COLOR") == null))
    }
    return if (report.status == CheckStatus.FAIL) DOCTOR_PROBLEMS else DOCTOR_OK
}

private fun check(app: String, springArgs: Array<String>, extraSources: Array<out Class<*>>): DoctorReport =
    try {
        SpringApplicationBuilder(DoctorCommandConfiguration::class.java, *extraSources)
            .web(WebApplicationType.NONE)
            .bannerMode(Banner.Mode.OFF)
            .logStartupInfo(false)
            .properties(
                mapOf(
                    DOCTOR_APP_PROPERTY to app,
                    // The report is the output; a failure to start is in it too, so Spring need not log it.
                    "logging.level.root" to "ERROR",
                    "logging.level.se.svt.oss" to "ERROR",
                    "logging.level.org.springframework.boot.SpringApplication" to "OFF",
                    "logging.level.org.springframework.boot.diagnostics" to "OFF",
                ),
            )
            .run(*springArgs)
            .use { it.getBean(Doctor::class.java).run() }
    } catch (e: Exception) {
        // Encore would not start with these settings either. Check what does not depend on them, and say why.
        val report = Doctor(app, null, null, null, MediaAnalyzer()).run()
        val settings = fail(
            DoctorGroups.SETTINGS,
            "settings",
            settingsProblem(e),
            "Encore will not start with these settings either. They come from application.yml, ./config, environment variables and --name=value arguments.",
        )
        report.copy(status = CheckStatus.FAIL, checks = listOf(settings) + report.checks)
    }

private val PARAMETER = Regex("""parameter (\w+)""")

/** Spring's reason the settings could not be bound, said in the settings' own names where it can be. */
internal fun settingsProblem(e: Throwable): String {
    val causes = generateSequence(e) { it.cause.takeIf { cause -> cause !== it } }.toList()
    val bind = causes.filterIsInstance<BindException>().firstOrNull() ?: return "could not be read: ${e.shortMessage()}"
    val innermost = causes.last()
    val parameter = PARAMETER.find(innermost.message.orEmpty())?.groupValues?.get(1)
    if (innermost is NullPointerException && parameter != null) {
        return "${bind.name}.${parameter.replace(Regex("([a-z0-9])([A-Z])"), "$1-$2").lowercase()} is not set"
    }
    return "${bind.name} could not be read: ${innermost.shortMessage()}"
}
