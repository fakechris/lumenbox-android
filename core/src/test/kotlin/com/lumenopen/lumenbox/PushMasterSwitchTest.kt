package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.push.ConnectionPushPreferences
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.push.PushSwitchOutcome
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/**
 * The switch that turns notifications from every installation off at once, and on again
 * (`INV-2763`): everything is stored on this phone first, and only then is an installation told;
 * what each installation had is kept and given back.
 */
class PushMasterSwitchTest {
    private val token = "LumenPushToken[7kP9mQvR2xW8nL4jF6tB1z]"

    /** The installations' side: one transport per reachable installation, remembering what each call saw. */
    private class Host(val store: InstallationStore, val reachable: Set<String>) {
        lateinit var coordinator: DevicePushSyncCoordinator
        val calls = mutableListOf<Call>()

        /** A call: which installation, what was asked of it, what level it was told, and what every level on this phone was at that moment. */
        data class Call(val installation: String, val method: String, val levelSent: String?, val levelsStored: Map<String, PushNotificationLevel>)

        fun transportFor(id: String): ApiTransport? {
            if (id !in reachable) return null
            return ApiTransport { request ->
                val body = request.body?.toString(StandardCharsets.UTF_8).orEmpty()
                val json = runCatching { LumenBoxJson.default.parseToJsonElement(body).jsonObject }.getOrNull()
                val levelSent = json?.get("level")?.jsonPrimitive?.content
                calls += Call(id, request.method, levelSent, store.listConnections().associate { it.id to coordinator.readPreferences(it.id).level })
                TransportResponse(
                    200,
                    emptyMap(),
                    """{"deviceId":"dev_1","connId":"${store.findById(id)!!.connId}","level":"${levelSent ?: "needs-you"}","updatedAt":"2026-12-07T10:00:00Z"}"""
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
        }
    }

    private fun store(tmpDir: File): InstallationStore = InstallationStore(InMemoryKeyStoreVault(), File(tmpDir, "store")).also { store ->
        for ((id, connId) in listOf("org-a" to "c_a", "org-b" to "c_b", "org-offline" to "c_off")) {
            store.addConnection(
                InstallationConnection(
                    id = id,
                    connId = connId,
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = id,
                    serverOriginOrRelayUrl = "https://$connId.lumenbox.example",
                ),
            )
        }
        store.saveCachedPushCapabilityToken(token, "fcm")
    }

    private fun host(tmpDir: File, reachable: Set<String> = setOf("org-a", "org-b")): Host {
        val store = store(tmpDir)
        return Host(store, reachable).also { host ->
            host.coordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> host.transportFor(id) },
            )
        }
    }

    private val allOff = mapOf(
        "org-a" to PushNotificationLevel.OFF,
        "org-b" to PushNotificationLevel.OFF,
        "org-offline" to PushNotificationLevel.OFF,
    )

    private fun Host.levels(): Map<String, PushNotificationLevel> =
        store.listConnections().associate { it.id to coordinator.readPreferences(it.id).level }

    private suspend fun DevicePushSyncCoordinator.seed(): Unit {
        savePreferencesLocal("org-b", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_ONLY))
        savePreferencesLocal("org-offline", ConnectionPushPreferences(level = PushNotificationLevel.OFF))
    }

    @Test
    fun `turning everything off stores every level first, then tells each installation`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-off").toFile()
        try {
            val host = host(tmpDir)
            host.coordinator.seed()

            val outcome = host.coordinator.turnAllOff()

            assertEquals(PushSwitchOutcome(told = listOf("org-a", "org-b"), notTold = listOf("org-offline")), outcome)
            assertEquals(allOff, host.levels())
            // Off is told as a removal.
            assertEquals(listOf("org-a" to "DELETE", "org-b" to "DELETE"), host.calls.map { it.installation to it.method })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `when nothing can be reached, every level is still stored off, and every installation is said to be untold`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-unreached").toFile()
        try {
            val host = host(tmpDir, reachable = emptySet())
            host.coordinator.seed()

            assertEquals(
                PushSwitchOutcome(told = emptyList(), notTold = listOf("org-a", "org-b", "org-offline")),
                host.coordinator.turnAllOff(),
            )
            assertEquals(allOff, host.levels())
            assertTrue(host.calls.isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `no installation is told before every level is stored off`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-order").toFile()
        try {
            val host = host(tmpDir)
            host.coordinator.seed()

            host.coordinator.turnAllOff()

            assertTrue(host.calls.isNotEmpty())
            for (call in host.calls) assertEquals(allOff, call.levelsStored, "${call.installation} was told before everything was stored")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `turning them on gives each installation back what it had, stored first too, and the one that was off stays off`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-on").toFile()
        try {
            val host = host(tmpDir)
            host.coordinator.seed()
            host.coordinator.turnAllOff()
            host.calls.clear()

            val outcome = host.coordinator.restoreAll()

            val restored = mapOf(
                "org-a" to PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS,
                "org-b" to PushNotificationLevel.NEEDS_YOU_ONLY,
                "org-offline" to PushNotificationLevel.OFF,
            )
            assertEquals(PushSwitchOutcome(told = listOf("org-a", "org-b"), notTold = listOf("org-offline")), outcome)
            assertEquals(restored, host.levels())
            val puts = host.calls.filter { it.method == "PUT" }
            assertEquals(listOf("org-a" to "needs-you-and-completions", "org-b" to "needs-you"), puts.map { it.installation to it.levelSent })
            for (call in host.calls) assertEquals(restored, call.levelsStored, "${call.installation} was told before everything was stored")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `restoring the level keeps quiet hours edited or cleared while notifications were off`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-quiet-hours").toFile()
        try {
            val host = host(tmpDir)
            val coordinator = host.coordinator
            val old = com.lumenopen.lumenbox.push.QuietHoursPreference("22:00", "07:00", "UTC")
            val updated = old.copy(startLocalTime = "21:00")
            for (id in listOf("org-a", "org-b")) {
                coordinator.savePreferencesLocal(id, coordinator.readPreferences(id).copy(quietHours = old))
            }
            coordinator.turnAllOff()
            coordinator.savePreferencesLocal("org-a", coordinator.readPreferences("org-a").copy(quietHours = updated))
            coordinator.savePreferencesLocal("org-b", coordinator.readPreferences("org-b").copy(quietHours = null))

            coordinator.restoreAll()

            assertEquals(updated, coordinator.readPreferences("org-a").quietHours)
            assertEquals(null, coordinator.readPreferences("org-b").quietHours)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `restoring before anything was switched off changes nothing`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-switch-nothing").toFile()
        try {
            val host = host(tmpDir)

            val outcome = host.coordinator.restoreAll()

            assertEquals(PushSwitchOutcome(told = listOf("org-a", "org-b"), notTold = listOf("org-offline")), outcome)
            assertTrue(host.calls.all { it.method == "PUT" })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `an installation is told until something changes here`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-told").toFile()
        try {
            val host = host(tmpDir, reachable = setOf("org-a"))
            val coordinator = host.coordinator

            assertFalse(coordinator.installationTold("org-a"))
            assertTrue(coordinator.syncConnectionPush("org-a"))
            assertTrue(coordinator.installationTold("org-a"))
            coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_ONLY))
            assertFalse(coordinator.installationTold("org-a"))
            assertTrue(coordinator.syncConnectionPush("org-a"))
            assertTrue(coordinator.installationTold("org-a"))
            // One this phone cannot reach is not told, and does not pretend to be.
            assertFalse(coordinator.syncConnectionPush("org-offline"))
            assertFalse(coordinator.installationTold("org-offline"))
            // A stale marker written for an earlier preference does not acknowledge a newer one.
            val sent = coordinator.readPreferences("org-a")
            coordinator.savePreferencesLocal("org-a", sent.copy(level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS))
            host.store.openOfflineStore("org-a").putText(
                "pushPreferences",
                "told",
                LumenBoxJson.default.encodeToString(ConnectionPushPreferences.serializer(), sent),
            )
            assertFalse(coordinator.installationTold("org-a"))
            assertTrue(coordinator.syncConnectionPush("org-a"))
            assertTrue(coordinator.installationTold("org-a"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a response that finishes after preferences changed reconciles before marking told and stays untold if unreachable`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-told-race").toFile()
        try {
            val store = store(tmpDir)
            lateinit var coordinator: DevicePushSyncCoordinator
            var mutateInFlight: (() -> Unit)? = null
            var reachable = true
            val wireCalls = mutableListOf<String>()
            val transport = ApiTransport { request ->
                mutateInFlight?.invoke()
                mutateInFlight = null
                val body = request.body?.toString(StandardCharsets.UTF_8).orEmpty()
                val json = runCatching { LumenBoxJson.default.parseToJsonElement(body).jsonObject }.getOrNull()
                val levelSent = json?.get("level")?.jsonPrimitive?.content
                wireCalls += if (levelSent != null) "${request.method} $levelSent" else request.method
                TransportResponse(
                    200,
                    emptyMap(),
                    """{"deviceId":"dev_1","connId":"c_a","level":"${levelSent ?: "needs-you"}","updatedAt":"2026-12-07T10:00:00Z"}"""
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
            coordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> if (id == "org-a" && reachable) transport else null },
            )

            // Mid-flight change during PUT while still online: reconciles to the newer level before marking told.
            coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS))
            mutateInFlight = {
                coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_ONLY))
            }
            assertTrue(coordinator.syncConnectionPush("org-a"))
            assertEquals(listOf("PUT needs-you-and-completions", "PUT needs-you"), wireCalls)
            assertTrue(coordinator.installationTold("org-a"))

            // Mid-flight change during DELETE while still online: reconciles back to NEEDS_YOU_ONLY before marking told.
            wireCalls.clear()
            coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.OFF))
            mutateInFlight = {
                coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_ONLY))
            }
            assertTrue(coordinator.syncConnectionPush("org-a"))
            assertEquals(listOf("DELETE", "PUT needs-you"), wireCalls)
            assertTrue(coordinator.installationTold("org-a"))

            // Mid-flight change followed by losing connectivity: cannot reconcile, so told stays false.
            wireCalls.clear()
            coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS))
            mutateInFlight = {
                coordinator.savePreferencesLocal("org-a", ConnectionPushPreferences(level = PushNotificationLevel.OFF))
                reachable = false
            }
            assertFalse(coordinator.syncConnectionPush("org-a"))
            assertEquals(listOf("PUT needs-you-and-completions"), wireCalls)
            assertFalse(coordinator.installationTold("org-a"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `concurrent ON PUT and OFF DELETE are serialized so an older PUT never lands after DELETE`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-serialized").toFile()
        try {
            val store = store(tmpDir)
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            var inFlight = 0
            var maxInFlight = 0
            val wireCalls = mutableListOf<String>()
            val transport = ApiTransport { request ->
                inFlight += 1
                if (inFlight > maxInFlight) maxInFlight = inFlight
                try {
                    if (!firstStarted.isCompleted) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    val body = request.body?.toString(StandardCharsets.UTF_8).orEmpty()
                    val json = runCatching { LumenBoxJson.default.parseToJsonElement(body).jsonObject }.getOrNull()
                    val levelSent = json?.get("level")?.jsonPrimitive?.content
                    wireCalls += if (levelSent != null) "${request.method} $levelSent" else request.method
                    TransportResponse(
                        200,
                        emptyMap(),
                        """{"deviceId":"dev_1","connId":"c_a","level":"${levelSent ?: "needs-you"}","updatedAt":"2026-12-07T10:00:00Z"}"""
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                } finally {
                    inFlight -= 1
                }
            }
            val coordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> if (id == "org-a") transport else null },
            )

            val onJob = async {
                coordinator.syncConnectionPush(
                    "org-a",
                    ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS),
                )
            }
            firstStarted.await()

            val offJob = async {
                coordinator.syncConnectionPush(
                    "org-a",
                    ConnectionPushPreferences(level = PushNotificationLevel.OFF),
                )
            }
            runCurrent()
            // While the ON PUT is still blocked (e.g. awaiting a 401 refresh retry), DELETE has not entered transport.
            assertEquals(1, inFlight)
            assertTrue(wireCalls.isEmpty())

            releaseFirst.complete(Unit)
            assertTrue(onJob.await())
            assertTrue(offJob.await())

            assertEquals(1, maxInFlight)
            assertEquals("PUT needs-you-and-completions", wireCalls.first())
            assertEquals("DELETE", wireCalls.last())
            assertTrue(wireCalls.drop(1).all { it == "DELETE" })
            assertEquals(PushNotificationLevel.OFF, coordinator.readPreferences("org-a").level)
            assertTrue(coordinator.installationTold("org-a"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `two coordinators sharing one store serialize concurrent ON PUT and OFF DELETE`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-cross-instance").toFile()
        try {
            val store = store(tmpDir)
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            var inFlight = 0
            var maxInFlight = 0
            val wireCalls = mutableListOf<String>()
            val transport = ApiTransport { request ->
                inFlight += 1
                if (inFlight > maxInFlight) maxInFlight = inFlight
                try {
                    if (!firstStarted.isCompleted) {
                        firstStarted.complete(Unit)
                        releaseFirst.await()
                    }
                    val body = request.body?.toString(StandardCharsets.UTF_8).orEmpty()
                    val json = runCatching { LumenBoxJson.default.parseToJsonElement(body).jsonObject }.getOrNull()
                    val levelSent = json?.get("level")?.jsonPrimitive?.content
                    wireCalls += if (levelSent != null) "${request.method} $levelSent" else request.method
                    TransportResponse(
                        200,
                        emptyMap(),
                        """{"deviceId":"dev_1","connId":"c_a","level":"${levelSent ?: "needs-you"}","updatedAt":"2026-12-07T10:00:00Z"}"""
                            .toByteArray(StandardCharsets.UTF_8),
                    )
                } finally {
                    inFlight -= 1
                }
            }
            val serviceCoordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> if (id == "org-a") transport else null },
            )
            val uiCoordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> if (id == "org-a") transport else null },
            )

            val servicePut = async {
                serviceCoordinator.syncConnectionPush(
                    "org-a",
                    ConnectionPushPreferences(level = PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS),
                )
            }
            firstStarted.await()

            val uiDelete = async {
                uiCoordinator.syncConnectionPush(
                    "org-a",
                    ConnectionPushPreferences(level = PushNotificationLevel.OFF),
                )
            }
            runCurrent()
            assertEquals(1, inFlight)
            assertTrue(wireCalls.isEmpty())

            releaseFirst.complete(Unit)
            assertTrue(servicePut.await())
            assertTrue(uiDelete.await())

            assertEquals(1, maxInFlight)
            assertEquals("PUT needs-you-and-completions", wireCalls.first())
            assertEquals("DELETE", wireCalls.last())
            assertTrue(wireCalls.drop(1).all { it == "DELETE" })
            assertEquals(PushNotificationLevel.OFF, uiCoordinator.readPreferences("org-a").level)
            assertTrue(uiCoordinator.installationTold("org-a"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `turnAllOff and restoreAll notify callers as soon as local levels are saved before network sync completes`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-push-local-callback").toFile()
        try {
            val store = store(tmpDir)
            var gate = CompletableDeferred<Unit>()
            val transport = ApiTransport { request ->
                gate.await()
                val body = request.body?.toString(StandardCharsets.UTF_8).orEmpty()
                val json = runCatching { LumenBoxJson.default.parseToJsonElement(body).jsonObject }.getOrNull()
                val levelSent = json?.get("level")?.jsonPrimitive?.content ?: "needs-you"
                TransportResponse(
                    200,
                    emptyMap(),
                    """{"deviceId":"dev_1","connId":"c_a","level":"$levelSent","updatedAt":"2026-12-07T10:00:00Z"}"""
                        .toByteArray(StandardCharsets.UTF_8),
                )
            }
            val coordinator = DevicePushSyncCoordinator(
                store = store,
                gatewayClient = PushGatewayClient(store = store),
                transportForConnection = { id -> if (id == "org-a") transport else null },
            )

            var notifiedOff = false
            var levelAtOffCallback: PushNotificationLevel? = null
            val offJob = async {
                coordinator.turnAllOff(
                    onLocalSaved = {
                        notifiedOff = true
                        levelAtOffCallback = coordinator.readPreferences("org-a").level
                    },
                )
            }
            runCurrent()
            // Network sync is still suspended on gate, yet local levels are saved and callback fired.
            assertTrue(notifiedOff)
            assertEquals(PushNotificationLevel.OFF, levelAtOffCallback)
            assertFalse(offJob.isCompleted)

            gate.complete(Unit)
            offJob.await()

            gate = CompletableDeferred()
            var notifiedOn = false
            var levelAtOnCallback: PushNotificationLevel? = null
            val onJob = async {
                coordinator.restoreAll(
                    onLocalSaved = {
                        notifiedOn = true
                        levelAtOnCallback = coordinator.readPreferences("org-a").level
                    },
                )
            }
            runCurrent()
            assertTrue(notifiedOn)
            assertEquals(PushNotificationLevel.NEEDS_YOU_AND_COMPLETIONS, levelAtOnCallback)
            assertFalse(onJob.isCompleted)

            gate.complete(Unit)
            onJob.await()
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
