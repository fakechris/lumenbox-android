package com.lumenopen.lumenbox.me

import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.OutboundActionDraft
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

/**
 * The diagnostics bundle (`INV-2763`), with canaries in everything a bundle must never carry — a
 * credential, a host name, an installation's name, its ids, a word of what was said — put where a
 * careless bundle would pick them up. Every word read back is the name of a state or a time.
 */
class DiagnosticsBundleTest {
    private val canaries = listOf(
        "CANARY-NAME-7f3a",
        "CANARY-ID-91c2",
        "CANARY-CONN-b8d4",
        "CANARY-HOST.example",
        "CANARY-TOKEN-5e6f",
        "CANARY-BODY-d7a8",
    )

    private fun seeded(store: InstallationStore): String {
        val name = canaries[0]
        val id = canaries[1]
        val connId = canaries[2]
        val host = canaries[3]
        val token = canaries[4]
        val body = canaries[5]
        store.addConnection(
            InstallationConnection(
                id = id,
                connId = connId,
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = name,
                serverOriginOrRelayUrl = "https://$host",
            ),
        )
        store.addConnection(
            InstallationConnection(
                id = "personal",
                connId = "c_personal",
                kind = InstallationConnection.Kind.PERSONAL_MAC,
                displayName = "Studio Mac",
                serverOriginOrRelayUrl = "https://relay.example",
            ),
        )
        store.updatePresence(id, InstallationPresence.HostSleeping(lastSeenAt = "2026-12-07T10:00:00Z"))
        val offline = store.openOfflineStore(id)
        InboxCache.write(
            offline,
            listOf(
                InboxItem(
                    id = body,
                    kind = "question",
                    title = body,
                    detail = body,
                    decision = true,
                    actions = listOf("answer"),
                    stepUpRequired = false,
                    agentName = name,
                ),
            ),
        )
        offline.enqueueOutboundAction(
            OutboundActionDraft(
                idempotencyKey = token,
                clientMessageId = "dec_$token",
                kind = "question_answer",
                path = "/api/v1/inbox/$body/answer",
                payloadJson = """{"action":"answer","text":"$body"}""",
                enqueuedAtEpochMillis = 1L,
            ),
        )
        offline.advanceDurableSeq(41)
        return id
    }

    @Test
    fun `the bundle holds no credential, host name, installation name, id, or word of what was said`() {
        val tmpDir = Files.createTempDirectory("lumenbox-diagnostics-bundle").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            seeded(store)

            val text = DiagnosticsBundle.text(
                builtAt = java.time.Instant.parse("2026-12-07T12:00:00Z"),
                appVersion = "1.2.3",
                appBuild = 7,
                installations = DiagnosticsBundle.collect(
                    store,
                    statusOf = { ConnectionStatuses.of(it.presence) },
                    pushLevelOf = { PushNotificationLevel.NEEDS_YOU_ONLY },
                ),
            )

            for (canary in canaries) {
                assertFalse(text.contains(canary.substringBefore('.')), "the bundle carries $canary")
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `every word read back is the name of a state or a time, and the numbers are the counts and the watermark`() {
        val tmpDir = Files.createTempDirectory("lumenbox-diagnostics-bundle-words").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            val id = seeded(store)

            val text = DiagnosticsBundle.text(
                builtAt = java.time.Instant.parse("2026-12-07T12:00:00Z"),
                appVersion = "1.2.3",
                appBuild = 7,
                installations = DiagnosticsBundle.collect(
                    store,
                    statusOf = { ConnectionStatuses.of(it.presence) },
                    pushLevelOf = { PushNotificationLevel.NEEDS_YOU_ONLY },
                ),
            )

            val objects = text.lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
            assertEquals(3, objects.size)
            val header = objects.first()
            assertEquals("lumenbox-diagnostics", header.string("type"))
            assertEquals("2026-12-07T12:00:00Z", header.string("builtAt"))
            assertEquals(2, header.number("installations"))

            val installation = objects.drop(1).single { "kind" in it && it.string("kind") == "organisation" }
            assertEquals("organisation", installation.string("kind"))
            assertEquals("mac_asleep", installation.string("connection"))
            assertEquals(41L, installation.number("durableSeq"))
            assertEquals(1L, installation.number("cachedNeedsYou"))
            assertEquals("needs-you-only", installation.string("pushLevel"))
            assertEquals("2026-12-07T10:00:00Z", installation.string("lastSeenAt"))

            val words = objects.flatMap { it.values }.filterIsInstance<JsonPrimitive>().filter { it.isString }
            val allowed = DiagnosticsBundle.kindNames + DiagnosticsBundle.connectionNames + DiagnosticsBundle.levelNames +
                setOf("lumenbox-diagnostics", "1.2.3")
            val instant = Regex("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?Z")
            for (word in words) {
                assertTrue(word.content in allowed || instant.matches(word.content), "a word that is neither a state nor a time: ${word.content}")
            }
            // The keys say what each number is.
            assertEquals(
                setOf("kind", "connection", "durableSeq", "pendingOutboundActions", "cachedNeedsYou", "pushLevel", "lastSeenAt"),
                objects.last().keys,
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `invalid lastSeenAt from a peer is omitted and valid offset timestamps are normalized`() {
        val tmpDir = Files.createTempDirectory("lumenbox-diagnostics-bundle-time").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store"))
            val id = seeded(store)
            store.updatePresence(id, InstallationPresence.HostSleeping(lastSeenAt = "CANARY-HOST.example"))
            store.updatePresence("personal", InstallationPresence.Disconnected(lastSeenAt = "2026-12-07T18:00:00+08:00"))

            val text = DiagnosticsBundle.text(
                builtAt = java.time.Instant.parse("2026-12-07T12:00:00Z"),
                appVersion = "1.2.3",
                appBuild = 7,
                installations = DiagnosticsBundle.collect(
                    store,
                    statusOf = { ConnectionStatuses.of(it.presence) },
                    pushLevelOf = { PushNotificationLevel.NEEDS_YOU_ONLY },
                ),
            )

            assertFalse(text.contains("CANARY"), "invalid lastSeenAt must not leak into the bundle")
            val objects = text.lines().filter { it.isNotBlank() }.map { Json.parseToJsonElement(it).jsonObject }
            val org = objects.drop(1).single { it.string("kind") == "organisation" }
            val personal = objects.drop(1).single { it.string("kind") == "personal-mac" }
            assertEquals("null", org.getValue("lastSeenAt").toString())
            assertEquals("2026-12-07T10:00:00Z", personal.string("lastSeenAt"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content

    private fun JsonObject.number(key: String): Long = getValue(key).jsonPrimitive.doubleOrNull?.toLong()
        ?: getValue(key).jsonPrimitive.booleanOrNull?.let { if (it) 1L else 0L }
        ?: error("$key is not a number")
}
