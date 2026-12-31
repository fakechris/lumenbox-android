package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.push.DevicePushSyncCoordinator
import com.lumenopen.lumenbox.push.DisplayedNotification
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.NativePushChannelAdapter
import com.lumenopen.lumenbox.push.NativePushRegistrationToken
import com.lumenopen.lumenbox.push.PushChannelKind
import com.lumenopen.lumenbox.push.PushGatewayClient
import com.lumenopen.lumenbox.push.WakeNotificationCoordinator
import com.lumenopen.lumenbox.relay.HostMuxHandlers
import com.lumenopen.lumenbox.relay.NoiseSymmetricState
import com.lumenopen.lumenbox.relay.NoiseTransportSession
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.RelayWebSocket
import com.lumenopen.lumenbox.relay.NoiseRelayException
import com.lumenopen.lumenbox.relay.ParsedPairingOffer
import com.lumenopen.lumenbox.relay.RelayWebSocketFactory
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.relay.VirtualHttpRequest
import com.lumenopen.lumenbox.relay.VirtualHttpResponse
import com.lumenopen.lumenbox.relay.VirtualStreamRequest
import com.lumenopen.lumenbox.relay.WebSocketRelayConnector
import com.lumenopen.lumenbox.relay.X25519Curve
import com.lumenopen.lumenbox.relay.X25519Keypair
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.session.PersonalMacSessionCoordinator
import com.lumenopen.lumenbox.session.PersonalMacSessionState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.storage.KeyStoreVault
import com.lumenopen.lumenbox.storage.VaultReadException
import com.lumenopen.lumenbox.conversation.SseFrame
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pairing is the sign-in (`docs/110 §3.2.1`, INV-2345): the host below is a personal installation's
 * phone relay as `src/web/phone-relay.ts` has it, in memory — the `Noise_NK` pairing that signs the
 * device in and answers its first token pair, the `Noise_IK` sessions that admit it by its key, and
 * the client API's frame behind them, which takes a bearer on every request and stream, rotates the
 * pair on `POST /api/v1/auth/refresh`, and answers `401` without one.
 */
class PersonalRelayCredentialsTest {
    private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64Decoder = Base64.getUrlDecoder()
    private val json = LumenBoxJson.default

    @Test
    fun `shared background users keep the live mux and cannot reopen it after final release`() = runTest {
        val (fixture, owner) = paired()
        try {
            val id = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!.connId
            val live = requireNotNull(owner.activeRelayMux())
            assertNull(owner.reconnectForDevice("retired-device"))
            assertNotNull(owner.reconnectForDevice(id))
            assertNotNull(owner.reconnectPairedDeviceTransport(id))
            assertTrue(live === owner.activeRelayMux())
            assertFalse(live.isClosed)
            owner.shutdown()
            assertTrue(live.isClosed)
            assertNull(owner.reconnectForDevice(id))
            assertNull(owner.activeRelayMux())
            assertEquals(id, fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)?.connId)
        } finally {
            owner.shutdown()
            fixture.close()
        }
    }

    @Test
    fun `pairing is the sign-in, so the answer's token pair is kept, the step-up key is registered, and requests carry the bearer`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            // What the Mac signed in is what the phone keeps: the refresh token in the installation's
            // own namespace, the access token in memory and nowhere else.
            val pairRequest = fixture.host.pairRequests.single()
            assertEquals(fixture.signer.keyId, pairRequest["stepUpKeyId"]?.jsonPrimitive?.contentOrNull)
            assertEquals(b64Encoder.encodeToString(fixture.signer.publicKeySpki()), pairRequest["stepUpPublicKey"]?.jsonPrimitive?.contentOrNull)
            assertEquals("lbxr_1", fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
            assertTrue(fixture.vault.written.none { it.toString(StandardCharsets.UTF_8).contains("lbxd_1") },
                "the access token must never be written to the vault")
            assertEquals("dev_1", (coordinator.state.value as PersonalMacSessionState.Online).deviceId)

            // Every request of the session carries it, and the Mac's frame answers.
            val response = coordinator.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/me"))
            assertEquals(200, response.statusCode)
            val seen = fixture.host.requests.last()
            assertEquals("/api/v1/me", seen.path)
            assertEquals("Bearer lbxd_1", authorization(seen.headers))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a stopped access token is refreshed through the session itself and the request retried once`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.host.accessExpired = true
            val before = fixture.host.requests.size
            val response = coordinator.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/changes"))
            assertEquals(200, response.statusCode)

            val after = fixture.host.requests.drop(before)
            val refresh = after.first { it.path == "/api/v1/auth/refresh" }
            assertEquals("POST", refresh.method)
            assertEquals("lbxr_1", json.parseToJsonElement(String(refresh.body!!, StandardCharsets.UTF_8)).jsonObject["refreshToken"]?.jsonPrimitive?.contentOrNull)
            assertFalse(refresh.headers["Idempotency-Key"].isNullOrBlank(), "the refresh carries a persisted Idempotency-Key")
            assertNull(authorization(refresh.headers), "the refresh is the credential; it carries no bearer")
            // The request that was refused went again, with what the refresh was answered.
            assertEquals("Bearer lbxd_2", authorization(after.last { it.path == "/api/v1/changes" }.headers))
            assertEquals("/api/v1/changes", after.last().path)
            // And the pair turned over where it is kept.
            assertEquals("lbxr_2", fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `the clock passing the access token's life refreshes before the first request, not after a refusal`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.clock.addAndGet(16 * 60 * 1_000L)
            val before = fixture.host.requests.size
            coordinator.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/conversations"))
            val after = fixture.host.requests.drop(before).map { it.path }
            assertEquals(listOf("/api/v1/auth/refresh", "/api/v1/conversations"), after)
            assertEquals("Bearer lbxd_2", authorization(fixture.host.requests.last().headers))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a process that starts with no access token in memory, as the notification service does, refreshes over the session it opens`() = runTest {
        val (fixture, first) = paired()
        try {
            first.closeActiveSession()
            val service = PersonalMacSessionCoordinator(
                store = fixture.store,
                connector = fixture.connector,
                vault = fixture.vault,
                lockDirectory = fixture.locks,
                clockMillis = fixture.clock::get,
            )
            service.reconnect()
            val before = fixture.host.requests.size
            val response = service.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/inbox"))
            assertEquals(200, response.statusCode)
            assertEquals(listOf("/api/v1/auth/refresh", "/api/v1/inbox"), fixture.host.requests.drop(before).map { it.path })
            assertEquals("Bearer lbxd_2", authorization(fixture.host.requests.last().headers))
            service.closeActiveSession()
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `the events and conversation streams open with the bearer, as the requests do`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            // The stream is a socket to the server for one request: the HTTP/1.1 answer comes off it,
            // and only the body is events.
            val frames: List<SseFrame> = kotlinx.coroutines.runBlocking {
                coordinator.sseConnector().openSseStream(StreamTarget.EVENTS, "/api/v1/events", "6").toList()
            }
            assertEquals(listOf(SseFrame(id = "7", event = "change", data = """{"seq":7}""")), frames)
            val open = fixture.host.streamOpens.single()
            assertEquals(StreamTarget.EVENTS, open.target)
            assertEquals("Bearer lbxd_1", authorization(open.headers))
            assertEquals("6", open.headers["Last-Event-ID"])
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `access-removed ends the pairing, wiping the installation and closing the session`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.host.deviceRemoved = true
            val transport = coordinator.activeApiTransport()!!
            val refused = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { transport.send(TransportRequest(method = "GET", path = "/api/v1/me")) }
            }
            assertTrue(refused.envelope.isAccessRemoved)
            assertFalse(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertNull(fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
            assertEquals(PersonalMacSessionState.Unpaired, coordinator.state.value)
            assertNull(coordinator.activeRelayMux())
            assertNull(coordinator.activeApiTransport())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a Mac from before the pairing was a sign-in, which answers no token pair, is talked to without a bearer`() = runTest {
        val (fixture, coordinator) = paired(signsIn = false)
        try {
            assertNull(fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
            assertNull(coordinator.activePairedDeviceTransport(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!.connId))
            val response = coordinator.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/me"))
            assertEquals(200, response.statusCode)
            assertNull(authorization(fixture.host.requests.last().headers))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `Personal push sync and background notification reads use only the signed-in pairing`() = runTest {
        val (fixture, foreground) = paired()
        val background = PersonalMacSessionCoordinator(
            store = fixture.store, connector = fixture.connector, vault = fixture.vault,
            lockDirectory = fixture.locks, clockMillis = fixture.clock::get,
        )
        try {
            val conn = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
            fixture.store.addConnection(organisationConnection())
            val gatewayBodies = mutableListOf<JsonObject>()
            fun capability(letter: Char) = "LumenPushToken[${letter.toString().repeat(22)}]"
            var native = "fixture-one"
            val push = DevicePushSyncCoordinator(
                store = fixture.store,
                gatewayClient = PushGatewayClient(fixture.store, gatewayOriginOverride = "https://gateway.invalid",
                    unauthenticatedRoundTrip = { origin, req ->
                        assertEquals("https://gateway.invalid", origin)
                        assertEquals("/v1/devices/register", req.path)
                        assertNull(authorization(req.headers))
                        gatewayBodies += json.parseToJsonElement(req.body!!.decodeToString()).jsonObject
                        TransportResponse(200, body = """{"token":"${capability(if (native == "fixture-one") 'A' else 'B')}"}""".encodeToByteArray())
                    },
                ),
                channelAdapters = listOf(NativePushChannelAdapter { NativePushRegistrationToken(PushChannelKind.FCM, native) }),
                transportForConnection = { id -> foreground.activePairedDeviceTransport(conn.connId).takeIf { id == conn.id } },
            )
            assertTrue(push.syncConnectionPush(conn.id))
            native = "fixture-two"
            assertTrue(push.syncConnectionPush(conn.id))
            assertEquals(listOf("fixture-one", "fixture-two"), gatewayBodies.map { it["pushToken"]?.jsonPrimitive?.content })
            assertEquals(1, gatewayBodies.map { it["deviceId"] }.distinct().size)
            val registrations = fixture.host.requests.filter { it.method == "PUT" && it.path == "/api/v1/devices/self/push" }
            assertEquals(2, registrations.size)
            for ((index, registration) in registrations.withIndex()) {
                assertEquals("Bearer lbxd_1", authorization(registration.headers))
                val body = json.parseToJsonElement(registration.body!!.decodeToString()).jsonObject
                assertEquals(conn.connId, body["connId"]?.jsonPrimitive?.content)
                assertEquals(capability(if (index == 0) 'A' else 'B'), body["pushToken"]?.jsonPrimitive?.content)
                assertFalse(registration.body.decodeToString().contains("fixture-"))
            }

            // Cold/background coordinator: the bearer is refreshed over the same Noise connection.
            val presence = fixture.store.findById(conn.id)?.presence
            assertNotNull(background.reconnectPairedDeviceTransport(conn.connId, publishPresence = false))
            assertEquals(presence, fixture.store.findById(conn.id)?.presence)
            assertNull(background.activePairedDeviceTransport("another-installation"))
            fixture.store.updateLockScreenRedaction(conn.id, true)
            val notifications = mutableListOf<DisplayedNotification>()
            val wake = WakeNotificationCoordinator(fixture.store, transportForConnection = {
                background.activePairedDeviceTransport(it.connId)
            }, postOrUpdateNotification = { notifications += it })
            fixture.host.dropNextRefreshReply = true
            wake.handleWakeMessage(WakePayload(conn.connId, 73))
            assertEquals(listOf(true), notifications.map { it.isGenericFallback })
            assertEquals("lbxr_1", fixture.store.readRefreshToken(conn.id))
            notifications.clear()
            wake.handleWakeMessage(WakePayload(conn.connId, 73))
            assertEquals(listOf(true, false), notifications.map { it.isGenericFallback })
            assertTrue(notifications.last().redactOnLockScreen)
            assertFalse(notifications.any { it.body.contains("fixture approval") })
            val link = LumenBoxDeepLinkRouter.parseOpenUri(notifications.last().deepLinkUri!!)!!
            assertEquals("approval:fixture", link.inboxId)
            assertEquals(conn.connId, LumenBoxDeepLinkRouter.resolveTargetConnection(fixture.store, link)?.connId)
            assertEquals(listOf("/api/v1/auth/refresh", "/api/v1/notifications/73"), fixture.host.requests.takeLast(2).map { it.path })
            assertEquals("Bearer lbxd_2", authorization(fixture.host.requests.last().headers))
            val attempts = fixture.host.requests.filter { it.path == "/api/v1/auth/refresh" }
            assertEquals(2, attempts.size)
            assertNotNull(attempts.first().headers["Idempotency-Key"])
            assertEquals(attempts.first().headers["Idempotency-Key"], attempts.last().headers["Idempotency-Key"])

            fixture.host.deviceRemoved = true
            assertNull(wake.enrich(WakePayload(conn.connId, 73)))
            assertNull(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
            assertNull(fixture.store.readRefreshToken(conn.id))
            assertNotNull(fixture.store.findById("org-1"))
            assertEquals(2, notifications.size)
            assertNull(LumenBoxDeepLinkRouter.resolveTargetConnection(fixture.store, link.copy(installationId = "org-1")))
        } finally {
            foreground.closeActiveSession()
            background.closeActiveSession()
            fixture.close()
        }
    }

    @Test
    fun `a delayed removal on a worker connection cannot wipe the new pairing`() = runTest {
        val (fixture, worker) = paired()
        try {
            val first = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
            val api = worker.activeApiTransport()!!
            val replacement = first.copy(connId = "replacement")
            fixture.host.beforeReply = {
                fixture.store.wipeConnection(first.id)
                fixture.store.addConnection(replacement)
                fixture.store.saveRefreshToken(first.id, "new-credential")
                fixture.store.openOfflineStore(first.id).putText("drafts", "1", "pending")
            }
            fixture.host.deviceRemoved = true
            assertThrows(CancellationException::class.java) {
                kotlinx.coroutines.runBlocking { api.send(TransportRequest(method = "GET", path = "/api/v1/me")) }
            }
            assertEquals(replacement.connId, fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)?.connId)
            assertEquals("new-credential", fixture.store.readRefreshToken(first.id))
            assertEquals("pending", fixture.store.openOfflineStore(first.id).getText("drafts", "1"))
        } finally {
            worker.closeActiveSession()
            fixture.close()
        }
    }

    @Test
    fun `retained API and push transports cannot call a replacement pairing under the same local id`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            val first = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
            val stale = coordinator.activePairedDeviceTransport(first.connId)!!
            val api = coordinator.activeApiTransport()!!
            coordinator.unpairLocalMac()
            val fresh = secret(0x66)
            fixture.host.showNewSecret(fresh)
            coordinator.pairAndConnect(fixture.offerUriFor(fresh), "Another fixture pairing", "Test phone")
            val current = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
            assertEquals(first.id, current.id)
            assertFalse(first.connId == current.connId)
            val requestCount = fixture.host.requests.size
            assertThrows(CancellationException::class.java) {
                kotlinx.coroutines.runBlocking { stale.send(TransportRequest(method = "GET", path = "/api/v1/notifications/73")) }
            }
            assertThrows(CancellationException::class.java) {
                kotlinx.coroutines.runBlocking { api.send(TransportRequest(method = "GET", path = "/api/v1/me")) }
            }
            assertNull(coordinator.activePairedDeviceTransport(first.connId))
            assertEquals(requestCount, fixture.host.requests.size)
            assertNotNull(coordinator.activePairedDeviceTransport(current.connId))
        } finally {
            coordinator.closeActiveSession()
            fixture.close()
        }
    }

    @Test
    fun `a refresh the server says was superseded is followed to the newer token this device kept, or the credentials go`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-refresh-superseded").toFile()
        try {
            val vault = RecordingVault()
            val store = InstallationStore(vault, tmpDir)
            val clock = AtomicLong(1_795_800_000_000L)
            store.addConnection(organisationConnection())
            store.saveRefreshToken("org-1", "lbxr_1")
            val presented = CopyOnWriteArrayList<String>()
            var newerKept = true
            var supersededWithNothingKept = false
            val tokenManager = OrganisationTokenManager(
                store = store,
                vault = vault,
                lockDirectory = File(tmpDir, "locks"),
                refreshRoundTrip = { _, request ->
                    val refreshToken = json.parseToJsonElement(String(request.body!!, StandardCharsets.UTF_8)).jsonObject["refreshToken"]!!.jsonPrimitive.content
                    presented.add(refreshToken)
                    when {
                        supersededWithNothingKept -> refused(409, "refresh-superseded")
                        refreshToken == "lbxr_1" && newerKept -> {
                            // Spent under another key by a process that kept the newer pair where this
                            // device keeps its tokens.
                            store.saveRefreshToken("org-1", "lbxr_2")
                            refused(409, "refresh-superseded")
                        }
                        refreshToken == "lbxr_1" -> refused(409, "refresh-superseded")
                        else -> tokens("lbxd_3", "lbxr_3")
                    }
                },
                clockMillis = clock::get,
            )
            tokenManager.seedAuthenticatedSession("org-1", "lbxd_1", 900, "lbxr_1")
            clock.addAndGet(16 * 60 * 1_000L)

            assertEquals("lbxd_3", kotlinx.coroutines.runBlocking { tokenManager.validAccessToken("org-1") })
            assertEquals(listOf("lbxr_1", "lbxr_2"), presented.toList())
            assertEquals("lbxr_3", store.readRefreshToken("org-1"))

            // Nothing newer was kept: the device has no credential left, and signs in again.
            supersededWithNothingKept = true
            presented.clear()
            clock.addAndGet(16 * 60 * 1_000L)
            val gone = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { tokenManager.validAccessToken("org-1") }
            }
            assertEquals(409, gone.statusCode)
            assertEquals("refresh-superseded", gone.envelope.code)
            assertEquals(listOf("lbxr_3"), presented.toList(), "the stored token was presented once, and not again")
            assertNull(store.readRefreshToken("org-1"))
            assertNull(tokenManager.peekAccessTokenInMemory("org-1"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a stream refused for a stopped bearer is opened once more with a refreshed one, from the same event`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.host.accessExpired = true
            // Real time: the stream's answer comes off another thread, which a test scheduler's clock outruns.
            val frames = kotlinx.coroutines.runBlocking { coordinator.sseConnector().openSseStream(StreamTarget.EVENTS, "/api/v1/events", "6").toList() }
            assertEquals(listOf(SseFrame(id = "7", event = "change", data = """{"seq":7}""")), frames)
            val opens = fixture.host.streamOpens
            assertEquals(listOf("Bearer lbxd_1", "Bearer lbxd_2"), opens.map { authorization(it.headers) })
            assertEquals(listOf("6", "6"), opens.map { it.headers["Last-Event-ID"] })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a stream refused with access-removed ends the pairing too, not only a request`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.host.deviceRemoved = true
            val refused = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.sseConnector().openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList() }
            }
            assertTrue(refused.envelope.isAccessRemoved)
            assertFalse(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertEquals(PersonalMacSessionState.Unpaired, coordinator.state.value)
            assertNull(coordinator.activeRelayMux())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a refused bearer is not sent again when another coordinator of this phone already turned the pair over`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            // The messaging service refreshed the pair while the app was in the background: the Mac holds
            // lbxd_2, and the store the refresh token it came with.
            fixture.host.rotateElsewhere()
            fixture.store.saveRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID, "lbxr_2")
            val before = fixture.host.requests.size
            val response = coordinator.activeApiTransport()!!.send(TransportRequest(method = "GET", path = "/api/v1/me"))
            assertEquals(200, response.statusCode)

            val after = fixture.host.requests.drop(before)
            val refresh = after.first { it.path == "/api/v1/auth/refresh" }
            assertEquals(
                "lbxr_2",
                json.parseToJsonElement(String(refresh.body!!, StandardCharsets.UTF_8)).jsonObject["refreshToken"]?.jsonPrimitive?.contentOrNull,
                "the stored token is spent, not the refused bearer again",
            )
            assertEquals("Bearer lbxd_3", authorization(after.last { it.path == "/api/v1/me" }.headers))
            assertEquals(listOf("/api/v1/me", "/api/v1/auth/refresh", "/api/v1/me"), after.map { it.path })
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `unreadable credentials preserve the pairing and drafts until the vault recovers`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            val pairing = fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)!!
            val offline = fixture.store.openOfflineStore(pairing.id)
            offline.putText("drafts", "pending", "kept")
            val requests = fixture.host.requests.size
            fixture.vault.unavailable = true
            assertNull(coordinator.activeApiTransport())
            assertNull(coordinator.activePairedDeviceTransport(pairing.connId))
            assertEquals(requests, fixture.host.requests.size)
            assertEquals(pairing.connId, fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID)?.connId)
            fixture.vault.unavailable = false
            assertEquals("kept", fixture.store.openOfflineStore(pairing.id).getText("drafts", "pending"))
            assertEquals(200, coordinator.activeApiTransport()!!.send(TransportRequest("GET", "/api/v1/me")).statusCode)
        } finally {
            coordinator.closeActiveSession()
            fixture.close()
        }
    }

    @Test
    fun `a pairing that signed in, whose credential is gone, is forgotten rather than talked to without a bearer`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            // The vault can no longer produce the refresh token.
            fixture.vault.write("conn.${PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID}", "refreshToken", ByteArray(0))
            assertNull(coordinator.activeApiTransport())
            assertEquals(PersonalMacSessionState.Unpaired, coordinator.state.value)
            assertFalse(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertNull(coordinator.activeRelayMux())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a pairing that cannot be written down is not left half-paired, and the next QR code pairs`() = runTest {
        val (fixture, coordinator) = unpaired()
        try {
            fixture.vault.failWritesOf = "refreshToken"
            assertThrows(java.security.KeyStoreException::class.java) { pairIt(fixture, coordinator) }
            assertFalse(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertEquals(PersonalMacSessionState.Unpaired, coordinator.state.value)
            assertNull(fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))

            // The first QR code was spent by the pairing that could not be written: a fresh one pairs.
            val fresh = secret(0x55)
            fixture.host.showNewSecret(fresh)
            fixture.vault.failWritesOf = null
            kotlinx.coroutines.runBlocking { coordinator.pairAndConnect(fixture.offerUriFor(fresh), "Studio MacBook Pro", "Pixel 9 Pro") }
            assertEquals("dev_2", (coordinator.state.value as PersonalMacSessionState.Online).deviceId)
            assertEquals("lbxr_1", fixture.store.readRefreshToken(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID))
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `the step-up key goes with its id or not at all, so half a registration is refused before anything is sent`() = runTest {
        val (fixture, _) = unpaired()
        try {
            val offer = ParsedPairingOffer.parse(fixture.offerUri, fixture.clock.get())
            val refused = assertThrows(NoiseRelayException::class.java) {
                kotlinx.coroutines.runBlocking {
                    fixture.connector.pairPhoneWithOffer(offer, X25519Keypair.generate(), "Pixel 9 Pro", "android", stepUpKeyId = "k", stepUpPublicKey = null)
                }
            }
            assertEquals("invalid_pair_request", refused.code)
            assertTrue(fixture.host.pairRequests.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `two refreshes of one device in one process wait for each other instead of overlapping the lock`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-overlapping-lock").toFile()
        try {
            val vault = RecordingVault()
            val store = InstallationStore(vault, tmpDir)
            val locks = File(tmpDir, "locks")
            store.addConnection(organisationConnection())
            val served = AtomicInteger()
            val roundTrip: suspend (String, TransportRequest) -> TransportResponse = { _, _ ->
                delay(200)
                val n = served.incrementAndGet()
                tokens("lbxd_s$n", "lbxr_s$n")
            }
            // As many token managers as coordinators: the app's and the messaging service's.
            val managers = (1..2).map { OrganisationTokenManager(store, vault, locks, roundTrip, clockMillis = { 0L }) }
            managers.forEach { it.seedAuthenticatedSession("org-1", "lbxd_1", 900, "lbxr_1") }

            val tokens = kotlinx.coroutines.runBlocking {
                coroutineScope { (0..1).map { async { managers[it].validAccessToken("org-1", forceRefresh = true) } }.awaitAll() }
            }
            // Both came back, in sequence: the first turned the pair over under the lock, the second
            // found that pair and turned it over again.
            assertEquals(setOf("lbxd_s1", "lbxd_s2"), tokens.toSet())
            assertEquals(2, served.get())
            assertEquals("lbxr_s2", store.readRefreshToken("org-1"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `another manager's new sign-in is the one every request and refresh of this phone uses`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-signed-in-again").toFile()
        try {
            val vault = RecordingVault()
            val store = InstallationStore(vault, tmpDir)
            val locks = File(tmpDir, "locks")
            val presented = CopyOnWriteArrayList<String>()
            val bearers = CopyOnWriteArrayList<String?>()
            var whileRefreshing: () -> Unit = {}
            val refresh: suspend (String, TransportRequest) -> TransportResponse = { _, request ->
                val token = json.parseToJsonElement(String(request.body!!, StandardCharsets.UTF_8)).jsonObject["refreshToken"]!!.jsonPrimitive.content
                presented.add(token)
                whileRefreshing()
                tokens("access-after-$token", "$token-next")
            }
            val (older, newer) = (1..2).map { OrganisationTokenManager(store, vault, locks, refresh, clockMillis = { 0L }) }
            fun signIn(manager: OrganisationTokenManager, session: String) = store.replacingDeviceSession {
                store.addConnection(organisationConnection().copy(connId = "conn_$session"))
                manager.seedAuthenticatedSession("org-1", "access-$session", 900, "refresh-$session")
            }
            suspend fun request() = older.createAuthenticatedTransport("org-1") { _, _, headers ->
                bearers.add(headers["Authorization"])
                TransportResponse(200, body = ByteArray(0))
            }.send(TransportRequest("GET", "/api/v1/inbox"))

            signIn(older, "first")
            request()
            signIn(newer, "second")
            assertNull(older.peekAccessTokenInMemory("org-1"))
            request()
            assertEquals(listOf<String?>("Bearer access-first", "Bearer access-after-refresh-second"), bearers.toList())
            assertEquals(listOf("refresh-second"), presented.toList())

            // Signed in again while a stream's refresh is out: its answer is dropped, and the stream goes on as the new sign-in.
            presented.clear()
            whileRefreshing = { whileRefreshing = {}; signIn(newer, "third") }
            assertEquals("access-after-refresh-third", older.validAccessToken("org-1", forceRefresh = true))
            assertEquals(listOf("refresh-second-next", "refresh-third"), presented.toList())
            assertEquals("refresh-third-next", store.readRefreshToken("org-1"))

            // Turning a pair over is not a new sign-in: each manager keeps the token it holds until that one ends.
            presented.clear()
            assertEquals("access-third", newer.validAccessToken("org-1"))
            assertEquals("access-after-refresh-third", older.validAccessToken("org-1"))
            assertTrue(presented.isEmpty())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a superseded refresh stops at three presentations and leaves a newer token it did not present`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-refresh-limit").toFile()
        try {
            val vault = RecordingVault()
            val store = InstallationStore(vault, tmpDir)
            val clock = AtomicLong(1_795_800_000_000L)
            store.addConnection(organisationConnection())
            store.saveRefreshToken("org-1", "lbxr_1")
            val presented = CopyOnWriteArrayList<String>()
            val tokenManager = OrganisationTokenManager(
                store = store,
                vault = vault,
                lockDirectory = File(tmpDir, "locks"),
                refreshRoundTrip = { _, request ->
                    val refreshToken = json.parseToJsonElement(String(request.body!!, StandardCharsets.UTF_8)).jsonObject["refreshToken"]!!.jsonPrimitive.content
                    presented.add(refreshToken)
                    // Every time, a newer token was kept that this refresh did not get to.
                    store.saveRefreshToken("org-1", "lbxr_${presented.size + 1}")
                    refused(409, "refresh-superseded")
                },
                clockMillis = clock::get,
            )
            tokenManager.seedAuthenticatedSession("org-1", "lbxd_1", 900, "lbxr_1")
            clock.addAndGet(16 * 60 * 1_000L)

            val stopped = assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking { tokenManager.validAccessToken("org-1") }
            }
            assertEquals(409, stopped.statusCode)
            assertEquals(listOf("lbxr_1", "lbxr_2", "lbxr_3"), presented.toList())
            assertEquals("lbxr_4", store.readRefreshToken("org-1"), "kept for the next refresh")
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `an expired QR code offered over a lost pairing changes nothing, as the pairing is read first`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.vault.write("conn.${PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID}", "refreshToken", ByteArray(0))
            val expired = "lumenbox://pair#hostPub=${Base64.getUrlEncoder().withoutPadding().encodeToString(fixture.hostStatic.publicKey)}" +
                "&relay=wss%3A%2F%2Frelay.lumenbox.com&route=rt_home_mac" +
                "&pairSecret=${Base64.getUrlEncoder().withoutPadding().encodeToString(secret(0x77))}&exp=1000"
            val refused = assertThrows(NoiseRelayException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.pairAndConnect(expired, "Studio MacBook Pro", "Pixel 9 Pro") }
            }
            assertEquals("expired_pairing_offer", refused.code)
            // Nothing was retired for a QR code that could not be read.
            assertTrue(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertNotNull(coordinator.activeRelayMux())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a retained stream cannot contact the replacement pairing`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            // A connector made for the first pairing, then the person unpaired and paired again.
            val stale = coordinator.sseConnector()
            coordinator.unpairLocalMac()
            val fresh = secret(0x66)
            fixture.host.showNewSecret(fresh)
            kotlinx.coroutines.runBlocking { coordinator.pairAndConnect(fixture.offerUriFor(fresh), "Studio MacBook Pro", "Pixel 9 Pro") }
            assertEquals("dev_2", (coordinator.state.value as PersonalMacSessionState.Online).deviceId)

            assertThrows(CancellationException::class.java) {
                kotlinx.coroutines.runBlocking { stale.openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList() }
            }
            assertTrue(fixture.store.findById(PersonalMacSessionCoordinator.PERSONAL_INSTALLATION_ID) != null)
            assertEquals("dev_2", (coordinator.state.value as PersonalMacSessionState.Online).deviceId)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun `a stream whose answer head never ends, or whose refusal body runs on, is given up rather than waited on`() = runTest {
        val (fixture, coordinator) = paired()
        try {
            fixture.host.streamScript = RelayHostState.StreamScript.ENDLESS_HEAD
            val endless = assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.sseConnector().openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList() }
            }
            if (!endless.message!!.contains("head exceeds")) throw AssertionError("endless head: ${endless.message}")

            fixture.host.streamScript = RelayHostState.StreamScript.HUGE_REFUSAL
            fixture.host.deviceRemoved = true
            val huge = assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.sseConnector().openSseStream(StreamTarget.EVENTS, "/api/v1/events", null).toList() }
            }
            if (!huge.message!!.contains("refusal body exceeds")) throw AssertionError("huge refusal: ${huge.message}")
        } finally {
            fixture.close()
        }
    }

    // MARK: - Fixture

    private class Fixture(
        val store: InstallationStore,
        val vault: RecordingVault,
        val locks: File,
        val connector: WebSocketRelayConnector,
        val host: RelayHostState,
        val signer: JcaP256StepUpSigner,
        val clock: AtomicLong,
        val tmpDir: File,
        val hostStatic: X25519Keypair,
    ) {
        val offerUri: String get() = offerUriFor(secret(0x44))

        /** The QR code the Mac shows for `secret`. */
        fun offerUriFor(secret: ByteArray): String =
            "lumenbox://pair#hostPub=${Base64.getUrlEncoder().withoutPadding().encodeToString(hostStatic.publicKey)}" +
                "&relay=wss%3A%2F%2Frelay.lumenbox.com&route=rt_home_mac" +
                "&pairSecret=${Base64.getUrlEncoder().withoutPadding().encodeToString(secret)}"

        fun close() {
            tmpDir.deleteRecursively()
        }
    }


    /** A phone with no personal Mac, a Mac to pair with, and a coordinator; `pairIt` pairs them. */
    private fun unpaired(signsIn: Boolean = true): Pair<Fixture, PersonalMacSessionCoordinator> {
        val tmpDir = Files.createTempDirectory("lumenbox-personal-credentials").toFile()
        val vault = RecordingVault()
        val store = InstallationStore(vault, tmpDir)
        val hostStatic = X25519Keypair.generate()
        val pairSecret = secret(0x44)
        val host = RelayHostState(hostStatic, pairSecret, signsIn)
        val connector = WebSocketRelayConnector(socketFactory = RelayWebSocketFactory { _, _ -> HostSocket(host) })
        val clock = AtomicLong(1_795_800_000_000L)
        val (signer, _) = JcaP256StepUpSigner.generate("key_stepup_android_1")
        val coordinator = PersonalMacSessionCoordinator(
            store = store,
            connector = connector,
            vault = vault,
            lockDirectory = File(tmpDir, "locks"),
            stepUpSigner = signer,
            clockMillis = clock::get,
        )
        val fixture = Fixture(store, vault, File(tmpDir, "locks"), connector, host, signer, clock, tmpDir, hostStatic)
        return fixture to coordinator
    }

    private fun pairIt(fixture: Fixture, coordinator: PersonalMacSessionCoordinator) {
        kotlinx.coroutines.runBlocking { coordinator.pairAndConnect(fixture.offerUri, "Studio MacBook Pro", "Pixel 9 Pro") }
    }

    private fun paired(signsIn: Boolean = true): Pair<Fixture, PersonalMacSessionCoordinator> {
        val (fixture, coordinator) = unpaired(signsIn)
        pairIt(fixture, coordinator)
        return fixture to coordinator
    }

    private fun organisationConnection() = InstallationConnection(
        id = "org-1",
        connId = "c_org_1",
        kind = InstallationConnection.Kind.ORGANISATION,
        displayName = "Alpha Enterprise",
        serverOriginOrRelayUrl = "https://alpha.lumenbox.example",
    )

    /** The vault with every write it was asked for, to show what is never written. */
    private class RecordingVault : KeyStoreVault {
        private val inner = InMemoryKeyStoreVault()
        val written = CopyOnWriteArrayList<ByteArray>()

        /** A key whose writes fail, as a Keystore that will not take them; null for none. */
        @Volatile
        var failWritesOf: String? = null

        override fun write(namespace: String, key: String, value: ByteArray) {
            if (key == failWritesOf) throw java.security.KeyStoreException("The Keystore cannot write $key now")
            written.add(value.copyOf())
            inner.write(namespace, key, value)
        }

        var unavailable = false
        override fun readChecked(namespace: String, key: String): ByteArray? {
            if (unavailable && key == "refreshToken") throw VaultReadException(java.security.KeyStoreException())
            return inner.read(namespace, key)
        }
        override fun read(namespace: String, key: String): ByteArray? = inner.read(namespace, key)

        override fun deleteNamespace(namespace: String) = inner.deleteNamespace(namespace)
    }

    private fun authorization(headers: Map<String, String>): String? =
        headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value

    private fun tokens(accessToken: String, refreshToken: String): TransportResponse = TransportResponse(
        statusCode = 200,
        headers = mapOf("content-type" to "application/json"),
        body = buildJsonObject {
            put("deviceId", "dev_1")
            put("tokenType", "Bearer")
            put("accessToken", accessToken)
            put("expiresInSeconds", 900)
            put("accessTokenExpiresAt", "2026-11-27T20:15:00Z")
            put("refreshToken", refreshToken)
            put("refreshTokenExpiresAt", "2026-12-27T20:00:00Z")
            put("scopes", JsonArray(listOf(JsonPrimitive("work:read"), JsonPrimitive("work:decide"), JsonPrimitive("devices:manage"))))
        }.toString().toByteArray(StandardCharsets.UTF_8),
    )

    private fun refused(status: Int, code: String): TransportResponse = TransportResponse(
        statusCode = status,
        headers = mapOf("content-type" to "application/json"),
        body = """{"code":"$code","error":"Refused.","requestId":"00000000-0000-4000-8000-000000000001"}""".toByteArray(StandardCharsets.UTF_8),
    )

    /** One `/api/v1` request as the host's frame saw it. */
    private data class SeenRequest(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray?)

    /**
     * The Mac as `src/web/phone-relay.ts` has it. With [signsIn] (the server since INV-2327) the
     * pairing answers the device's first token pair, and nothing in a session is answered without its
     * bearer; without it, the server before, which did neither.
     */
    private class RelayHostState(
        val hostStatic: X25519Keypair,
        firstPairSecret: ByteArray,
        val signsIn: Boolean,
    ) {
        private val json = LumenBoxJson.default

        private fun authorization(headers: Map<String, String>): String? =
            headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value

        val pairRequests = CopyOnWriteArrayList<JsonObject>()
        val requests = CopyOnWriteArrayList<SeenRequest>()
        val streamOpens = CopyOnWriteArrayList<VirtualStreamRequest>()
        val registeredDevices = LinkedHashMap<String, ByteArray>()
        val sockets = CopyOnWriteArrayList<HostSocket>()

        /** The secrets this Mac showed, and the ones already spent: a QR code is one-time. */
        private val shownSecrets = CopyOnWriteArrayList<ByteArray>()
        private val spentSecrets = CopyOnWriteArrayList<ByteArray>()

        /** How a stream is answered, besides the frame's own decision. */
        enum class StreamScript { ANSWER, ENDLESS_HEAD, HUGE_REFUSAL }

        @Volatile
        var streamScript = StreamScript.ANSWER

        /** The pair the device currently holds, as the store has it. */
        var access = "lbxd_1"
        var refresh = "lbxr_1"
        private var generation = 1
        private val spentRefreshTokens = mutableSetOf<String>()
        /** What an attempt was answered, by its `Idempotency-Key` and the refresh token it presented. */
        private val answeredAttempts = HashMap<String, Pair<String, String>>()

        /** The Mac expired the access token (a 401 `api-credential-expired`), as after its fifteen minutes. */
        @Volatile
        var accessExpired = false
        @Volatile
        var dropNextRefreshReply = false

        /** Another process of this phone refreshed the pair: the Mac holds one this coordinator has not seen. */
        fun rotateElsewhere() {
            spentRefreshTokens.add(refresh)
            generation += 1
            access = "lbxd_$generation"
            refresh = "lbxr_$generation"
            accessExpired = false
        }

        /** The person removed this phone: every credential of it is refused (`401 access-removed`). */
        @Volatile
        var deviceRemoved = false

        private val b64Encoder = Base64.getUrlEncoder().withoutPadding()

        init {
            shownSecrets.add(firstPairSecret)
        }

        /** The Mac shows a new QR code: a secret no phone has spent. */
        fun showNewSecret(secret: ByteArray) {
            shownSecrets.add(secret)
        }

        /** Takes the secret of a QR code: false unless it is one this Mac showed and no phone has spent. */
        fun takeSecret(secret: ByteArray): Boolean {
            if (shownSecrets.none { it.contentEquals(secret) }) return false
            if (spentSecrets.any { it.contentEquals(secret) }) return false
            spentSecrets.add(secret)
            return true
        }

        var beforeReply: (() -> Unit)? = null

        val handlers: HostMuxHandlers = object : HostMuxHandlers {
            override suspend fun onHttpRequest(req: VirtualHttpRequest, deviceId: String?): VirtualHttpResponse {
                requests.add(SeenRequest(req.method, req.path, req.headers, req.body?.copyOf()))
                beforeReply?.invoke()
                val path = req.path
                return when {
                    req.method == "POST" && path == "/api/v1/auth/refresh" -> {
                        val response = refresh(req)
                        if (dropNextRefreshReply) {
                            dropNextRefreshReply = false
                            awaitCancellation()
                        }
                        response
                    }
                    !signsIn -> ok("""{"ok":true}""")
                    deviceRemoved -> error(401, "access-removed")
                    req.method == "PUT" && path == "/api/v1/devices/self/push" ->
                        admit(authorization(req.headers)) ?: ok(
                            """{"deviceId":"$deviceId","connId":"conn_mac_$deviceId","level":"needs-you","updatedAt":"2026-11-28T10:00:00Z"}""",
                        )
                    path == "/api/v1/notifications/73" -> admit(authorization(req.headers)) ?: ok(
                        """{"seq":73,"kind":"approval","itemId":"approval:fixture","title":"Review","body":"fixture approval","at":"2026-11-28T10:00:00Z"}""",
                    )
                    else -> admit(authorization(req.headers)) ?: ok("""{"ok":true,"deviceId":"dev_1"}""")
                }
            }

            override suspend fun onOpenStream(req: VirtualStreamRequest, stream: com.lumenopen.lumenbox.relay.DuplexRelayStream, deviceId: String?) {
                streamOpens.add(req)
                when (streamScript) {
                    StreamScript.ENDLESS_HEAD -> {
                        // An answer whose head never ends.
                        stream.send(("HTTP/1.1 200 OK\r\n" + "x".repeat(20 * 1024)).toByteArray(StandardCharsets.UTF_8))
                        stream.close()
                        return
                    }
                    StreamScript.HUGE_REFUSAL -> {
                        stream.send(("HTTP/1.1 401 X\r\ncontent-type: application/json\r\n\r\n" + "x".repeat(70 * 1024)).toByteArray(StandardCharsets.UTF_8))
                        stream.close()
                        return
                    }
                    StreamScript.ANSWER -> Unit
                }
                val refused = if (signsIn) (if (deviceRemoved) error(401, "access-removed") else admit(authorization(req.headers))) else null
                // A stream is a socket to the server for one request: the phone reads the HTTP/1.1 answer off it.
                if (refused != null) {
                    stream.send("HTTP/1.1 ${refused.status} X\r\ncontent-type: application/json\r\nconnection: close\r\n\r\n".toByteArray(StandardCharsets.UTF_8) + refused.body)
                } else {
                    stream.send(
                        ("HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\n" +
                            "id: 7\nevent: change\ndata: {\"seq\":7}\n\n").toByteArray(StandardCharsets.UTF_8),
                    )
                }
                stream.close()
            }
        }

        private fun admit(bearer: String?): VirtualHttpResponse? = when {
            bearer == null -> error(401, "api-credential-needed")
            accessExpired || bearer != "Bearer $access" -> error(401, "api-credential-expired")
            else -> null
        }

        /** `POST /api/v1/auth/refresh`: one rotation per refresh token, the same answer again under the same `Idempotency-Key`. */
        private fun refresh(req: VirtualHttpRequest): VirtualHttpResponse {
            if (deviceRemoved) return error(401, "access-removed")
            val body = json.parseToJsonElement(String(req.body ?: ByteArray(0), StandardCharsets.UTF_8)).jsonObject
            val presented = body["refreshToken"]?.jsonPrimitive?.contentOrNull
            val key = req.headers.entries.firstOrNull { it.key.equals("Idempotency-Key", ignoreCase = true) }?.value
                ?: return error(400, "api-param-invalid")
            if (presented == refresh) {
                answeredAttempts[key]?.let { if (it.first == presented) return ok(it.second) }
                spentRefreshTokens.add(refresh)
                generation += 1
                access = "lbxd_$generation"
                refresh = "lbxr_$generation"
                accessExpired = false
                val pair = tokensJson()
                answeredAttempts[key] = presented to pair
                return ok(pair)
            }
            // Spent under some other key: answered again only as the attempt, key and token, that spent it was.
            answeredAttempts[key]?.let { if (it.first == presented) return ok(it.second) }
            return if (spentRefreshTokens.contains(presented)) error(409, "refresh-superseded") else error(401, "api-credential-invalid")
        }

        fun tokensJson(): String = buildJsonObject {
            put("deviceId", "dev_1")
            put("tokenType", "Bearer")
            put("accessToken", access)
            put("expiresInSeconds", 900)
            put("accessTokenExpiresAt", "2026-11-27T20:15:00Z")
            put("refreshToken", refresh)
            put("refreshTokenExpiresAt", "2026-12-27T20:00:00Z")
            put("scopes", JsonArray(listOf(JsonPrimitive("work:read"), JsonPrimitive("work:decide"), JsonPrimitive("devices:manage"))))
        }.toString()

        fun ok(body: String): VirtualHttpResponse =
            VirtualHttpResponse(200, mapOf("content-type" to "application/json"), body.toByteArray(StandardCharsets.UTF_8))

        fun error(status: Int, code: String): VirtualHttpResponse = VirtualHttpResponse(
            status,
            mapOf("content-type" to "application/json"),
            """{"code":"$code","error":"Refused.","requestId":"00000000-0000-4000-8000-000000000001"}""".toByteArray(StandardCharsets.UTF_8),
        )
    }

    /**
     * One socket to the Mac: the pairing (`pair_hello` / `pair_ready`), then the sessions (`ik_hello` /
     * `ik_ready`), each answered inside `Noise_NK` / `Noise_IK` as `src/mobile-relay/connectors.ts` does,
     * with the host's multiplexer carrying `/api/v1` to [RelayHostState.handlers].
     */
    private class HostSocket(private val host: RelayHostState) : RelayWebSocket {
        private val json = LumenBoxJson.default
        private val textListeners = CopyOnWriteArrayList<(String) -> Unit>()
        private val binaryListeners = CopyOnWriteArrayList<(ByteArray) -> Unit>()
        private val closeListeners = CopyOnWriteArrayList<(Int, String) -> Unit>()
        private var hostMux: RelayMux? = null
        private var closed = false
        private val b64Encoder = Base64.getUrlEncoder().withoutPadding()
        private val b64Decoder = Base64.getUrlDecoder()

        init {
            host.sockets.add(this)
        }

        override fun sendText(text: String) {
            if (closed) return
            val env = json.parseToJsonElement(text).jsonObject
            when (env["type"]?.jsonPrimitive?.contentOrNull) {
                "client_connect" -> emitText("""{"type":"client_connected"}""")
                "pair_hello" -> pair(env["message"]!!.jsonPrimitive.content)
                "ik_hello" -> admit(env["message"]!!.jsonPrimitive.content)
            }
        }

        private fun pair(message1Base64: String) {
            val msg1 = b64Decoder.decode(message1Base64)
            val sym = NoiseSymmetricState("Noise_NK_25519_ChaChaPoly_SHA256")
            sym.mixHash("lumenbox-relay/1".toByteArray(StandardCharsets.UTF_8))
            sym.mixHash(host.hostStatic.publicKey)
            val clientEphPub = msg1.copyOfRange(0, 32)
            sym.mixHash(clientEphPub)
            sym.mixKey(X25519Curve.diffieHellman(host.hostStatic.privateKey, clientEphPub))
            val request = json.parseToJsonElement(String(sym.decryptAndHash(msg1.copyOfRange(32, msg1.size)), StandardCharsets.UTF_8)).jsonObject
            host.pairRequests.add(request)
            val shown = b64Decoder.decode(request["pairSecret"]!!.jsonPrimitive.content)
            check(host.takeSecret(shown)) { "Pairing secret unknown or already used" }

            // `register` in `src/web/phone-relay.ts`: one device, signed in by the pairing, its key kept for the sessions.
            val deviceStaticPub = b64Decoder.decode(request["deviceStaticPub"]!!.jsonPrimitive.content)
            val deviceId = "dev_${host.registeredDevices.size + 1}"
            host.registeredDevices[deviceId] = deviceStaticPub

            val hostEph = X25519Keypair.generate()
            sym.mixHash(hostEph.publicKey)
            sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientEphPub))
            val reply = buildJsonObject {
                put("deviceId", deviceId)
                put("connId", "conn_mac_$deviceId")
                put("scopes", JsonArray(listOf(JsonPrimitive("work:read"), JsonPrimitive("work:decide"), JsonPrimitive("devices:manage"))))
                if (host.signsIn) put("tokens", json.parseToJsonElement(host.tokensJson()).jsonObject)
            }.toString().toByteArray(StandardCharsets.UTF_8)
            emitText(
                buildJsonObject {
                    put("type", "pair_ready")
                    put("message", b64Encoder.encodeToString(hostEph.publicKey + sym.encryptAndHash(reply)))
                }.toString(),
            )
        }

        private fun admit(message1Base64: String) {
            val msg1 = b64Decoder.decode(message1Base64)
            val sym = NoiseSymmetricState("Noise_IK_25519_ChaChaPoly_SHA256")
            sym.mixHash("lumenbox-relay/1".toByteArray(StandardCharsets.UTF_8))
            sym.mixHash(host.hostStatic.publicKey)
            val clientEphPub = msg1.copyOfRange(0, 32)
            sym.mixHash(clientEphPub)
            sym.mixKey(X25519Curve.diffieHellman(host.hostStatic.privateKey, clientEphPub))
            val clientStaticPub = sym.decryptAndHash(msg1.copyOfRange(32, 80))
            sym.mixKey(X25519Curve.diffieHellman(host.hostStatic.privateKey, clientStaticPub))
            sym.decryptAndHash(msg1.copyOfRange(80, msg1.size))

            // Only a device the Mac still holds, by the key it was paired with.
            val deviceId = host.registeredDevices.entries.firstOrNull { it.value.contentEquals(clientStaticPub) }?.key
                ?: run {
                    close(4003, "Unknown device public key")
                    return
                }

            val hostEph = X25519Keypair.generate()
            sym.mixHash(hostEph.publicKey)
            sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientEphPub))
            sym.mixKey(X25519Curve.diffieHellman(hostEph.privateKey, clientStaticPub))
            val welcome = buildJsonObject {
                put("deviceId", deviceId)
                put("scopes", JsonArray(listOf(JsonPrimitive("work:read"), JsonPrimitive("devices:manage"))))
            }.toString().toByteArray(StandardCharsets.UTF_8)
            val encWelcome = sym.encryptAndHash(welcome)
            val initiatorSplit = sym.splitInitiator()
            // Host send/receive are the swapped initiator receive/send!
            val mux = RelayMux(
                role = RelayMux.Role.HOST,
                session = NoiseTransportSession(send = initiatorSplit.receive, receive = initiatorSplit.send),
                sendWire = { wire -> binaryListeners.forEach { it(wire) } },
                deviceId = deviceId,
                handlers = host.handlers,
            )
            hostMux = mux
            emitText(
                buildJsonObject {
                    put("type", "ik_ready")
                    put("message", b64Encoder.encodeToString(hostEph.publicKey + encWelcome))
                }.toString(),
            )
        }

        override fun sendBinary(bytes: ByteArray) {
            if (!closed) hostMux?.receiveWire(bytes)
        }

        override fun onText(listener: (String) -> Unit) {
            textListeners.add(listener)
        }

        override fun onBinary(listener: (ByteArray) -> Unit) {
            binaryListeners.add(listener)
        }

        override fun onClose(listener: (Int, String) -> Unit) {
            closeListeners.add(listener)
        }

        override fun close(code: Int, reason: String) {
            if (!closed) {
                closed = true
                closeListeners.forEach { it(code, reason) }
            }
        }

        private fun emitText(text: String) {
            textListeners.forEach { it(text) }
        }
    }
}

/** A pairing secret, told apart by its first byte. */
private fun secret(first: Int): ByteArray = ByteArray(32) { (first + it).toByte() }
