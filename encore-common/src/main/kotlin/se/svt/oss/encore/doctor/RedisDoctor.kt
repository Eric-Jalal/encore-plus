// SPDX-FileCopyrightText: 2026 Eric Jalal
//
// SPDX-License-Identifier: EUPL-1.2

package se.svt.oss.encore.doctor

import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisCommandExecutionException
import io.lettuce.core.RedisURI
import io.lettuce.core.SocketOptions
import io.lettuce.core.api.sync.RedisCommands
import io.lettuce.core.json.JsonPath
import se.svt.oss.encore.config.RedisProperties
import se.svt.oss.encore.doctor.DoctorGroups.REDIS
import java.net.UnknownHostException
import java.time.Duration

private val TIMEOUT: Duration = Duration.ofSeconds(5)
private const val MIN_REDIS_MAJOR = 8

/** Checks the Redis in encore-settings.redis.uri with a connection of its own, so it works when Encore's would not. */
class RedisDoctor(private val properties: RedisProperties) {

    fun check(): List<DoctorCheck> {
        val uri = try {
            RedisURI.create(properties.uri).apply { timeout = TIMEOUT }
        } catch (e: Exception) {
            return listOf(fail(REDIS, "connection", "encore-settings.redis.uri is not a Redis URI: ${e.shortMessage()}"))
        }
        val where = describe(uri)
        val client = RedisClient.create(uri)
        client.options = ClientOptions.builder()
            .autoReconnect(false)
            .socketOptions(SocketOptions.builder().connectTimeout(TIMEOUT).build())
            .build()
        return try {
            client.connect().use { connection -> checks(connection.sync(), where) }
        } catch (e: Exception) {
            val unknownHost = generateSequence<Throwable>(e) { it.cause.takeIf { cause -> cause !== it } }.any { it is UnknownHostException }
            listOf(
                fail(
                    REDIS,
                    "connection",
                    "cannot use $where: ${if (unknownHost) uri.host?.let { "the name $it does not resolve" } ?: "a host name does not resolve" else e.shortMessage()}",
                    "Check encore-settings.redis.uri, and that Redis runs and this host can reach it.",
                ),
            )
        } finally {
            client.shutdown(Duration.ZERO, Duration.ofSeconds(2))
        }
    }

    private fun checks(commands: RedisCommands<String, String>, where: String): List<DoctorCheck> {
        commands.ping()
        val server = parseInfo(commands.info("server"))
        val valkey = server["valkey_version"]
        val version = server["redis_version"].orEmpty()
        val major = version.substringBefore('.').toIntOrNull() ?: 0
        val serverCheck = when {
            valkey != null -> warn(
                REDIS,
                "server",
                "Valkey $valkey at $where",
                "Encore is tested with Redis $MIN_REDIS_MAJOR. Valkey may work when it has the JSON and Search modules.",
            )

            major < MIN_REDIS_MAJOR -> warn(
                REDIS,
                "server",
                "Redis $version at $where",
                "Encore needs Redis $MIN_REDIS_MAJOR or newer, which has the JSON and Search modules built in.",
            )

            else -> ok(REDIS, "server", "Redis $version at $where")
        }
        return listOf(serverCheck, modules(commands), persistence(commands))
    }

    /** Tries the module commands Encore itself sends: FT._LIST when it starts, JSON.GET for every job. */
    private fun modules(commands: RedisCommands<String, String>): DoctorCheck {
        val missing = buildList {
            if (unknownCommand { commands.ftList() }) add("Search")
            if (unknownCommand { commands.jsonGetRaw("${properties.prefix}:doctor:no-such-job", JsonPath.ROOT_PATH) }) add("JSON")
        }
        return if (missing.isEmpty()) {
            ok(REDIS, "modules", "JSON and Search answer")
        } else {
            fail(
                REDIS,
                "modules",
                "the ${missing.joinToString(" and ")} module${if (missing.size > 1) "s are" else " is"} missing",
                "Use Redis $MIN_REDIS_MAJOR or newer (the redis:8 image, or Redis' own packages), which has both built in.",
            )
        }
    }

    private fun unknownCommand(command: () -> Any?): Boolean = try {
        command()
        false
    } catch (e: RedisCommandExecutionException) {
        e.message.orEmpty().contains("unknown command", ignoreCase = true)
    }

    private fun persistence(commands: RedisCommands<String, String>): DoctorCheck {
        if (parseInfo(commands.info("persistence"))["aof_enabled"] == "1") {
            return ok(REDIS, "persistence", "append-only file on")
        }
        val save = try {
            commands.configGet("save")["save"]
        } catch (_: RedisCommandExecutionException) {
            return ok(REDIS, "persistence", "could not tell: this Redis does not allow CONFIG GET")
        }
        return if (save.isNullOrBlank()) {
            warn(
                REDIS,
                "persistence",
                "off: queued jobs are lost when Redis restarts",
                "Turn on appendonly or snapshots (save) for production.",
            )
        } else {
            ok(REDIS, "persistence", "snapshots (save $save)")
        }
    }

    /** Where Redis is, without the password the URI may carry. */
    private fun describe(uri: RedisURI): String {
        val tls = if (uri.isSsl) " with TLS" else ""
        return if (uri.sentinels.isNotEmpty()) {
            "sentinel ${uri.sentinels.joinToString(",") { "${it.host}:${it.port}" }} (${uri.sentinelMasterId})$tls"
        } else {
            "${uri.host}:${uri.port}$tls"
        }
    }

    private fun parseInfo(info: String): Map<String, String> = info.lineSequence()
        .filter { ':' in it && !it.startsWith('#') }
        .associate { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
}
