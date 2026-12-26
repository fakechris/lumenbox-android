package com.lumenopen.lumenbox.app.health

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ReleaseHealthTest {
    private val record = HealthRecord("0.5.11", "123", 35, channel("release"),
        id = "e1531c4a-755e-43cb-8104-ef1c502b0169", startup = "ready")

    @Test fun sharedFixtureAndRetryIdentity() {
        val fixture = """{"schema":1,"id":"e1531c4a-755e-43cb-8104-ef1c502b0169","platform":"android","version":"0.5.11","build":"123","osMajor":35,"channel":"standard","startup":"ready","session":"crash","anr":false,"safeMode":false}"""
        val crash = record.terminal(Exit.CRASH)
        assertEquals(Json.parseToJsonElement(fixture), Json.parseToJsonElement(crash.payload()))
        assertEquals(crash.payload(), codec.decodeFromString<HealthRecord>(crash.payload()).payload())
        assertNotEquals(record.id, HealthRecord("0.5.11", "123", 35, "standard").id)
    }

    @Test fun replayByChannelExcludesUnknownEvidence() {
        assertEquals("dev", channel("debug"))
        for ((variant, expected) in listOf("release" to "standard", "gmsRelease" to "gms")) {
            val ready = record.copy(channel = channel(variant))
            val opening = ready.copy(startup = "pending")
            val rows = listOf(
                ready.terminal(Exit.NORMAL), opening.terminal(Exit.CRASH),
                ready.terminal(Exit.ANR), opening.terminal(Exit.UNKNOWN),
                ready.copy(session = "crash").terminal(Exit.UNKNOWN),
            ).map { codec.decodeFromString<HealthRecord>(it.payload()) }
            assertTrue(rows.all { it.channel == expected })
            assertEquals(1 to 4, rows.count { it.startup == "failed" } to rows.count { it.startup != "unknown" })
            assertEquals(2 to 4, rows.count { it.session == "clean" } to rows.count { it.session != "unknown" })
            assertEquals(1 to 3, rows.count { it.anr == true } to rows.count { it.anr != null })
            assertNull(rows[3].anr)
            assertEquals("unknown", rows[3].session)
            assertEquals("failed", opening.terminal(Exit.ANR).startup)
        }
    }

    @Test fun fingerprintsOnlyAppMethods() {
        val system = StackTraceElement("android.Widget", "draw", "/private/path", 7)
        fun app(line: Int) = StackTraceElement("com.lumenopen.lumenbox.Screen", "open", "secret.kt", line)
        assertNull(stackHash(arrayOf(system)))
        val hash = stackHash(arrayOf(system, app(1)))
        assertEquals(hash, stackHash(arrayOf(app(12))))
        assertTrue(hash!!.matches(Regex("[0-9a-f]{64}")))
        assertFalse(record.copy(stackHash = hash).payload().contains("secret"))
        assertThrows(IllegalArgumentException::class.java) { record.copy(stackHash = "/private").payload() }
    }

    @Test fun consentCannotMoveToAnotherCollectorOrOverrideAnAdminVeto() {
        val target = Destination("https://example.org", "fixture")
        val policy = Policy(true, target)
        assertNull(policy.effective(true, null).destination)
        assertNull(policy.effective(true, "https://other.example.org").destination)
        assertEquals(Policy(false, null), policy.effective(false, target.origin))
        assertEquals(Policy(false, null), policy.copy(enabled = false).effective(true, target.origin))
        assertEquals(target, policy.effective(true, target.origin).destination)
    }

    @Test fun requiresDedicatedHttpsDestination() {
        listOf(null, "http://example.org", "https://user@example.org", "https://example.org/path",
            "https://example.org#fragment", "https://example.org?token", "https://example.org:70000")
            .forEach { assertNull(destination(it, "fixture")) }
        val origin = "https://example.org"
        assertNull(destination(origin, null))
        assertNull(destination(origin, "bad\nheader"))
        val request = healthRequest(destination(origin, "fixture")!!, record)
        assertEquals("POST", request.method)
        assertEquals("$origin/v1/release-health", request.url.toString())
        assertEquals("Bearer fixture", request.header("Authorization"))
        assertEquals(setOf("Authorization"), request.headers.names())
        assertTrue(listOf(429, 500, 503).all(::shouldRetry))
        assertFalse(listOf(204, 302, 400, 401, 409).any(::shouldRetry))
    }
}
