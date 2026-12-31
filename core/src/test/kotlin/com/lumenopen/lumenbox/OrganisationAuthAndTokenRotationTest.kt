package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OAuthExchangeOutcome
import com.lumenopen.lumenbox.auth.OAuthProviderKind
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.auth.PkceGenerator
import com.lumenopen.lumenbox.auth.PkceOAuthClient
import com.lumenopen.lumenbox.auth.matchesOAuthCallbackAddress
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.security.JcaP256StepUpSigner
import com.lumenopen.lumenbox.security.StepUpChallenge
import com.lumenopen.lumenbox.security.StepUpRegisteredKey
import com.lumenopen.lumenbox.security.StepUpSecurityPolicy
import com.lumenopen.lumenbox.security.StepUpSigner
import com.lumenopen.lumenbox.security.StepUpVerifier
import com.lumenopen.lumenbox.session.OrganisationOnboardingState
import com.lumenopen.lumenbox.session.OrganisationSessionCoordinator
import com.lumenopen.lumenbox.session.OrganisationDiscoveryError
import com.lumenopen.lumenbox.session.organisationDiscoveryError
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class OrganisationAuthAndTokenRotationTest {
    @ParameterizedTest
    @ValueSource(strings = ["profile-revoked", "refresh-revoked", "refresh-rotated"])
    fun `account name follows the current device after signing into the same organisation again`(late: String) = runTest {
        val root = Files.createTempDirectory("lumenbox-account").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(root, "store"))
            val clock = AtomicLong(0)
            val oldResponse = CompletableDeferred<TransportResponse>()
            val oldRequestStarted = CompletableDeferred<Unit>()
            val tokenManager = OrganisationTokenManager(
                store, vault, File(root, "locks"),
                refreshRoundTrip = { _, request ->
                    assertEquals("/api/v1/auth/refresh", request.path)
                    assertTrue(request.body!!.toString(StandardCharsets.UTF_8).contains("refresh-device-a"))
                    oldRequestStarted.complete(Unit)
                    oldResponse.await()
                },
                clockMillis = clock::get,
            )
            var holdOldRequest = false
            var newResponse = memberResponse("device-b", "Member B")
            val coordinator = OrganisationSessionCoordinator(
                store, vault, PkceOAuthClient(unauthenticatedRoundTrip = { _, _ ->
                    error("The account read must not make unauthenticated requests")
                }), tokenManager,
                authenticatedRoundTrip = { _, request, headers ->
                    assertEquals("GET", request.method)
                    assertEquals("/api/v1/me", request.path)
                    when (headers["Authorization"]) {
                        "Bearer access-device-a" -> {
                            if (holdOldRequest) {
                                oldRequestStarted.complete(Unit)
                                oldResponse.await()
                            } else {
                                memberResponse("device-a", "Member A")
                            }
                        }
                        "Bearer access-device-b" -> newResponse
                        else -> error("Unrecognised test account")
                    }
                },
            )
            val origin = "https://org.example"
            val installationId = coordinator.deriveOrganisationConnectionId(origin)
            val session = store.observeOrganisationSession(installationId)

            fun signIn(device: String) {
                store.addConnection(InstallationConnection(
                    id = installationId,
                    connId = "conn_$device",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Test Organisation",
                    serverOriginOrRelayUrl = origin,
                ))
                tokenManager.seedAuthenticatedSession(installationId, "access-$device", refreshToken = "refresh-$device")
            }

            signIn("device-a")
            val firstSession = checkNotNull(session.first())
            val retained = coordinator.transportForOrganisation(installationId)
            assertEquals("Member A", coordinator.fetchMemberName(installationId, firstSession))

            holdOldRequest = true
            if (late.startsWith("refresh")) clock.set(901_000)
            val pending = async { coordinator.fetchMemberName(installationId, firstSession) }
            oldRequestStarted.await()
            coordinator.signOutLocally(installationId)
            assertNull(session.first())
            assertNull(coordinator.fetchMemberName(installationId, firstSession))
            signIn("device-b")
            val secondSession = checkNotNull(session.first())
            assertEquals("conn_device-b", secondSession)

            // Neither a revocation nor a successful rotation for the old device can modify the new sign-in.
            val response = if (late == "refresh-rotated") {
                TransportResponse(
                    statusCode = 200,
                    body = """{"accessToken":"rotated-device-a","refreshToken":"rotated-refresh-a"}""".toByteArray(),
                )
            } else {
                TransportResponse(
                    statusCode = 401,
                    body = """{"code":"access-removed","error":"Device signed out"}""".toByteArray(),
                )
            }
            oldResponse.complete(response)
            pending.join()
            assertTrue(pending.isCancelled)
            val stale = runCatching { retained.send(TransportRequest("GET", "/api/v1/me")) }
            assertTrue(stale.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals("refresh-device-b", store.readRefreshToken(installationId))
            assertEquals("Member B", coordinator.fetchMemberName(installationId, secondSession))

            // Never render a name if the response was meant for a different device.
            newResponse = memberResponse("device-a", "Member A")
            assertNull(coordinator.fetchMemberName(installationId, secondSession))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun memberResponse(device: String, name: String) = TransportResponse(statusCode = 200, body = """
        {
          "id": "synthetic-member", "name": "$name", "role": "driver",
          "credential": {
            "id": "$device", "kind": "device", "label": "Android", "scopes": [],
            "createdAt": "2026-01-01T00:00:00Z", "expiresAt": "2026-01-01T00:15:00Z"
          }
        }
    """.trimIndent().toByteArray())

    @Test
    fun `discovery classifies HTTP errors with or without an API envelope`() = runTest {
        for ((status, expected) in listOf(
            401 to OrganisationDiscoveryError.AccessDenied,
            403 to OrganisationDiscoveryError.AccessDenied,
            404 to OrganisationDiscoveryError.MissingEndpoint,
            405 to OrganisationDiscoveryError.MissingEndpoint,
            503 to OrganisationDiscoveryError.Other,
        )) {
            for (body in listOf("<html>Forbidden</html>", """{"code":"access-removed","error":"Denied"}""")) {
                val client = PkceOAuthClient(unauthenticatedRoundTrip = { _, request ->
                    assertEquals("/api/v1/meta", request.path)
                    TransportResponse(status, body = body.toByteArray())
                })
                val failure = runCatching { client.discoverServer("https://corp.lumenbox.example") }.exceptionOrNull()
                assertEquals(body.startsWith("{"), failure is ApiEnvelopeException)
                assertEquals(expected, organisationDiscoveryError(checkNotNull(failure)))
            }
        }
    }

    @Test
    fun `organisation discovery distinguishes address connectivity certificate and server errors`() {
        val errors = listOf(
            OrganisationAuthException(AuthProblem.MALFORMED_SERVER_ADDRESS, argument = "raw detail") to OrganisationDiscoveryError.Address,
            java.net.UnknownHostException("raw detail") to OrganisationDiscoveryError.Network,
            java.net.ConnectException("raw detail") to OrganisationDiscoveryError.Network,
            javax.net.ssl.SSLHandshakeException("raw detail") to OrganisationDiscoveryError.Certificate,
            OrganisationAuthException(AuthProblem.NOT_ORGANISATION_SERVER) to OrganisationDiscoveryError.Server,
        )
        errors.forEach { (error, expected) ->
            assertEquals(expected, organisationDiscoveryError(error))
        }
    }

    @Test
    fun `RFC 7636 Appendix B S256 PKCE vector and strict HTTPS origin normalization`() {
        // Official RFC 7636 Appendix B test vector:
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            PkceGenerator.computeS256Challenge(verifier),
        )

        val generated = PkceGenerator.generateCodeVerifier()
        assertEquals(43, generated.length)

        val client = PkceOAuthClient(
            unauthenticatedRoundTrip = { _, _ -> TransportResponse(404) },
        )
        assertEquals(
            "https://lumenbox.acme.example",
            client.normalizeOrganisationOrigin("  lumenbox.acme.example:443  "),
        )
        val httpErr = assertThrows(OrganisationAuthException::class.java) {
            client.normalizeOrganisationOrigin("http://lumenbox.acme.example")
        }
        assertEquals(AuthProblem.HTTPS_REQUIRED, httpErr.problem)
    }

    @Test
    fun `OAuth callback normalizes only scheme host and HTTPS default port`() {
        val redirect = "https://return.example/oauth/callback"
        val response = "?code=fixture&state=test"
        assertTrue(matchesOAuthCallbackAddress("HTTPS://RETURN.EXAMPLE:443/oauth/callback$response", redirect))
        assertTrue(matchesOAuthCallbackAddress("https://return.example:8443/oauth/callback$response", "https://return.example:8443/oauth/callback"))
        for (other in listOf(
            "http://return.example/oauth/callback", "https://sub.return.example/oauth/callback",
            "https://return.example:444/oauth/callback", "https://return.example/oauth", "$redirect/",
            "$redirect/extra", "https://return.example/oauth/%63allback", "https://return.example/oauth/./callback",
            "https://user@return.example/oauth/callback", "lumenbox://oauth/callback",
        )) {
            assertFalse(matchesOAuthCallbackAddress(other + response, redirect), other)
        }
        for (suffix in listOf("?", "?code=other", "#", "#fragment")) {
            assertFalse(matchesOAuthCallbackAddress(redirect + response, redirect + suffix), suffix)
        }
        assertFalse(matchesOAuthCallbackAddress(redirect + response + "#", redirect))
    }

    @Test
    fun `DingTalk and Feishu PKCE with the standard app callback`() =
        verifyPkceFlow("lumenbox://oauth/callback", "https://return.example/oauth/callback")

    @Test
    fun `DingTalk and Feishu PKCE with a verified App Link`() =
        verifyPkceFlow("https://return.example/oauth/callback", "lumenbox://oauth/callback")

    private fun verifyPkceFlow(redirect: String, otherRedirect: String) = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2255-oauth").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            val clock = AtomicLong(1_795_800_000_000L)

            var lastChallengeSent: String? = null
            var returnAskedToJoin = true
            var registeredStepUpKeyId: String? = null
            var registeredStepUpSpki: String? = null

            val roundTrip: suspend (String, TransportRequest, Map<String, String>) -> TransportResponse = { origin, req, _ ->
                assertEquals("https://corp.lumenbox.example", origin)
                when {
                    req.method == "GET" && req.path == "/api/v1/meta" -> {
                        TransportResponse(
                            200,
                            emptyMap(),
                            """
                            {
                              "api": "1.7",
                              "server": "0.4.13",
                              "installation": {"mode": "organisation"},
                              "capabilities": ["getMeta", "listAuthProviders", "startOAuth", "exchangeOAuthCode"],
                              "preview": []
                            }
                            """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    req.method == "GET" && req.path == "/api/v1/auth/providers" -> {
                        TransportResponse(
                            200,
                            emptyMap(),
                            """
                            {
                              "items": [
                                {"id": "dingtalk", "type": "dingtalk", "displayName": "钉钉企业自建登录"},
                                {"id": "feishu", "type": "feishu", "displayName": "飞书企业登录"}
                              ]
                            }
                            """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    req.method == "POST" && req.path == "/api/v1/auth/oauth/start" -> {
                        val obj = LumenBoxJson.default.parseToJsonElement(String(req.body!!, StandardCharsets.UTF_8)).jsonObject
                        assertEquals("S256", obj["codeChallengeMethod"]?.jsonPrimitive?.contentOrNull)
                        assertEquals(redirect, obj["redirectUri"]?.jsonPrimitive?.contentOrNull)
                        lastChallengeSent = obj["codeChallenge"]?.jsonPrimitive?.contentOrNull
                        val state = obj["state"]!!.jsonPrimitive.content
                        val provider = obj["provider"]!!.jsonPrimitive.content
                        TransportResponse(
                            200,
                            emptyMap(),
                            """{"authorizationUrl":"https://login.dingtalk.example/oauth2/auth?provider=$provider&state=$state","state":"$state","expiresAt":"2026-11-28T10:10:00Z"}"""
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    req.method == "POST" && req.path == "/api/v1/auth/oauth/exchange" -> {
                        val obj = LumenBoxJson.default.parseToJsonElement(String(req.body!!, StandardCharsets.UTF_8)).jsonObject
                        val verifier = obj["codeVerifier"]!!.jsonPrimitive.content
                        assertEquals(redirect, obj["redirectUri"]?.jsonPrimitive?.contentOrNull)
                        // Verify PKCE S256 matches the challenge committed during oauth/start!
                        assertEquals(lastChallengeSent, PkceGenerator.computeS256Challenge(verifier))
                        registeredStepUpKeyId = obj["stepUpKeyId"]?.jsonPrimitive?.contentOrNull
                        // The contract's name for the key's public half: `stepUpPublicKey`.
                        registeredStepUpSpki = obj["stepUpPublicKey"]?.jsonPrimitive?.contentOrNull
                        assertEquals(setOf("provider", "code", "codeVerifier", "redirectUri", "deviceName", "platform", "stepUpKeyId", "stepUpPublicKey"), obj.keys)

                        if (returnAskedToJoin) {
                            // `DeviceSignIn { status: asked_to_join, message }`: no credential is issued.
                            TransportResponse(
                                200,
                                emptyMap(),
                                """{"status":"asked_to_join","message":"已通知组织管理员审批你的账号"}"""
                                    .toByteArray(StandardCharsets.UTF_8),
                            )
                        } else {
                            // `DeviceSignIn { status: authenticated, tokens, me }`.
                            TransportResponse(
                                200,
                                emptyMap(),
                                """
                                {
                                  "status": "authenticated",
                                  "tokens": {
                                    "deviceId": "dev_android_7",
                                    "tokenType": "Bearer",
                                    "accessToken": "lbxd_access_initial",
                                    "expiresInSeconds": 900,
                                    "accessTokenExpiresAt": "2026-11-28T10:15:00Z",
                                    "refreshToken": "lbxr_refresh_1",
                                    "refreshTokenExpiresAt": "2026-12-28T10:00:00Z",
                                    "scopes": ["work:read", "work:decide", "devices:manage"]
                                  },
                                  "me": {
                                    "id": "p_dee",
                                    "name": "Dee",
                                    "role": "driver",
                                    "credential": {"id": "cred_1", "kind": "device", "label": "Pixel 9", "scopes": ["work:read"], "createdAt": "2026-11-28T10:00:00Z", "expiresAt": "2027-11-28T10:00:00Z"}
                                  }
                                }
                                """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                            )
                        }
                    }
                    else -> TransportResponse(404)
                }
            }

            val oauthClient = PkceOAuthClient(
                unauthenticatedRoundTrip = { base, req -> roundTrip(base, req, req.headers) },
                configuredRedirectUri = redirect,
            )
            val tokenManager = OrganisationTokenManager(
                store = store,
                vault = vault,
                lockDirectory = File(tmpDir, "locks"),
                refreshRoundTrip = { base, req -> roundTrip(base, req, req.headers) },
                clockMillis = clock::get,
            )
            val (stepUpSigner, _) = JcaP256StepUpSigner.generate("key_stepup_android_1")
            val coordinator = OrganisationSessionCoordinator(
                store = store,
                vault = vault,
                oauthClient = oauthClient,
                tokenManager = tokenManager,
                stepUpSigner = stepUpSigner,
                authenticatedRoundTrip = roundTrip,
                clockMillis = clock::get,
            )

            val orphan = assertThrows(OrganisationAuthException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.handleOAuthCallback("$redirect?state=stale&code=stale")
                }
            }
            assertEquals(AuthProblem.NO_PENDING_SIGN_IN, orphan.problem)
            assertEquals(OrganisationOnboardingState.LoginRequestExpired, coordinator.onboardingState.value)

            val providers = coordinator.discoverProviders("corp.lumenbox.example")
            assertEquals(2, providers.size)
            // `AuthProvider { id, type, displayName }`: the id is what the sign-in names, the type is the vendor.
            assertEquals("dingtalk", providers[0].id)
            assertEquals(OpenEnum.Known(OAuthProviderKind.DINGTALK, "dingtalk"), providers[0].type)
            assertEquals("feishu", providers[1].id)
            assertEquals(OpenEnum.Known(OAuthProviderKind.FEISHU, "feishu"), providers[1].type)
            assertEquals("钉钉企业自建登录", providers[0].displayName)

            val ready = coordinator.onboardingState.value as OrganisationOnboardingState.ProvidersReady
            val unconfigured = PkceOAuthClient(unauthenticatedRoundTrip = { _, _ -> error("No request without a redirect") })
            val configError = assertThrows(OrganisationAuthException::class.java) {
                kotlinx.coroutines.runBlocking { unconfigured.startPkceAuthorization(ready.discovery, "dingtalk") }
            }
            assertEquals(AuthProblem.OAUTH_REDIRECT_NOT_CONFIGURED, configError.problem)

            // Even the matching state cannot move a sign-in to a different return address.
            val addressTestState = coordinator.beginCustomTabsSignIn(ready.discovery, "dingtalk").substringAfter("state=")
            val differentAddress = assertThrows(OrganisationAuthException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.handleOAuthCallback("$otherRedirect?code=fixture&state=$addressTestState")
                }
            }
            assertEquals(AuthProblem.UNEXPECTED_OAUTH_CALLBACK_PATH, differentAddress.problem)
            assertNull(differentAddress.argument)
            assertNull(registeredStepUpSpki)

            coordinator.beginCustomTabsSignIn(ready.discovery, "dingtalk")
            val tamperedErr = assertThrows(OrganisationAuthException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.handleOAuthCallback("$redirect?code=auth_code_1&state=forged_state")
                }
            }
            assertEquals(AuthProblem.OAUTH_STATE_MISMATCH, tamperedErr.problem)

            // 2. Unactivated directory user receives asked_to_join state cleanly without creating a connection
            val authUrl1 = coordinator.beginCustomTabsSignIn(ready.discovery, "dingtalk")
            coordinator.resetOnboarding()
            val state1 = authUrl1.substringAfter("state=")
            val outcome1 = coordinator.handleOAuthCallback(
                "$redirect?code=auth_code_pending&state=${URLEncoder.encode(state1, "UTF-8")}"
            )
            assertTrue(outcome1 is OAuthExchangeOutcome.AskedToJoin)
            // The server's sentence is passed through as it came; the app has the words when it sends none.
            assertEquals("已通知组织管理员审批你的账号", (outcome1 as OAuthExchangeOutcome.AskedToJoin).message)
            val askedState = coordinator.onboardingState.value as OrganisationOnboardingState.AskedToJoin
            assertEquals("已通知组织管理员审批你的账号", askedState.message)
            assertEquals(0, store.listConnections().size)

            // 3. Once activated, Feishu PKCE exchange registers hardware SPKI key, creates isolated connection, and holds 15m token in memory only
            returnAskedToJoin = false
            coordinator.discoverProviders("https://corp.lumenbox.example")
            val ready2 = coordinator.onboardingState.value as OrganisationOnboardingState.ProvidersReady
            val authUrl2 = coordinator.beginCustomTabsSignIn(ready2.discovery, "feishu")
            val state2 = authUrl2.substringAfter("state=")
            val outcome2 = coordinator.handleOAuthCallback(
                "$redirect?code=auth_code_active&state=${URLEncoder.encode(state2, "UTF-8")}",
                deviceName = "Pixel 9",
            )
            assertTrue(outcome2 is OAuthExchangeOutcome.Authenticated)
            assertEquals("key_stepup_android_1", registeredStepUpKeyId)
            assertNotNull(registeredStepUpSpki)

            val connId = coordinator.deriveOrganisationConnectionId("https://corp.lumenbox.example")
            assertEquals("key_stepup_android_1", coordinator.registeredStepUpKeyId(connId))
            val savedConn = store.findById(connId)
            assertNotNull(savedConn)
            assertEquals("corp.lumenbox.example", savedConn!!.displayName, "the contract names no organisation: the origin's host is the name")
            assertEquals("lbxd_access_initial", tokenManager.peekAccessTokenInMemory(connId))
            assertEquals("lbxr_refresh_1", store.readRefreshToken(connId))
            // Access token is NEVER stored in the persistent vault!
            assertNull(vault.read("conn.$connId", "accessToken"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `CrossProcessFileLock serializes concurrent token refreshes, replays Idempotency-Key on lost response, and wipes on 401 access-removed`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2255-rotation").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            val clock = AtomicLong(1_795_800_000_000L)

            // Pair 1 Personal Mac + 2 Organisations to prove surgical isolation on 401 access-removed
            store.addConnection(
                InstallationConnection(
                    id = "personal-mac",
                    connId = "c_mac",
                    kind = InstallationConnection.Kind.PERSONAL_MAC,
                    displayName = "Home Mac mini",
                    serverOriginOrRelayUrl = "wss://relay.lumenbox.com",
                )
            )
            store.addConnection(
                InstallationConnection(
                    id = "org-keep",
                    connId = "c_keep",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Keep Org",
                    serverOriginOrRelayUrl = "https://keep.lumenbox.example",
                )
            )
            store.saveRefreshToken("org-keep", "rt_keep_1")

            store.addConnection(
                InstallationConnection(
                    id = "org-target",
                    connId = "c_target",
                    kind = InstallationConnection.Kind.ORGANISATION,
                    displayName = "Target Org",
                    serverOriginOrRelayUrl = "https://target.lumenbox.example",
                )
            )
            store.openOfflineStore("org-target").putText("inboxSnapshot", "items", """[{"id":"i1","kind":"question","summary":"Cached?"}]""")

            val refreshCalls = AtomicInteger(0)
            val seenIdempotencyKeys = CopyOnWriteArrayList<String>()
            var simulateNetworkDropOnce = false
            var revokeAccess = false

            val tokenManager = OrganisationTokenManager(
                store = store,
                vault = vault,
                lockDirectory = File(tmpDir, "locks"),
                refreshRoundTrip = { _, req ->
                    val idem = req.headers["Idempotency-Key"]!!
                    seenIdempotencyKeys.add(idem)
                    if (simulateNetworkDropOnce) {
                        simulateNetworkDropOnce = false
                        throw RuntimeException("Simulated subway tunnel connection reset after server rotated token")
                    }
                    if (revokeAccess) {
                        return@OrganisationTokenManager TransportResponse(
                            401,
                            emptyMap(),
                            """{"code":"access-removed","error":"Employee left directory"}""".toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    val count = refreshCalls.incrementAndGet()
                    TransportResponse(
                        200,
                        emptyMap(),
                        """
                        {
                          "accessToken": "lbxd_rotated_$count",
                          "expiresInSeconds": 900,
                          "refreshToken": "lbxr_rotated_$count"
                        }
                        """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                    )
                },
                clockMillis = clock::get,
            )

            tokenManager.seedAuthenticatedSession(
                connectionId = "org-target",
                accessToken = "lbxd_initial",
                expiresInSeconds = 900L,
                refreshToken = "lbxr_initial",
            )

            // Advance clock 15 minutes so access token expires -> 8 concurrent coroutines race to refresh!
            clock.addAndGet(901_000L)
            val tokens = (1..8).map {
                async { tokenManager.validAccessToken("org-target") }
            }.awaitAll()

            // Exactly ONE refresh request hit the server across all 8 racing coroutines!
            assertEquals(1, refreshCalls.get())
            assertTrue(tokens.all { it == "lbxd_rotated_1" })
            assertEquals("lbxr_rotated_1", store.readRefreshToken("org-target"))

            // Expire again, drop the network mid-flight, then retry -> MUST send the exact same Idempotency-Key!
            clock.addAndGet(901_000L)
            seenIdempotencyKeys.clear()
            simulateNetworkDropOnce = true
            assertThrows(RuntimeException::class.java) {
                kotlinx.coroutines.runBlocking {
                    tokenManager.validAccessToken("org-target")
                }
            }
            val recoveredToken = tokenManager.validAccessToken("org-target")
            assertEquals("lbxd_rotated_2", recoveredToken)
            assertEquals(2, seenIdempotencyKeys.size)
            assertEquals(seenIdempotencyKeys[0], seenIdempotencyKeys[1])

            // Verify Cookie header is stripped on authenticated calls and 401 access-removed wipes ONLY org-target
            val transport = tokenManager.createAuthenticatedTransport("org-target") { _, _, headers ->
                assertFalse(headers.keys.any { it.equals("cookie", ignoreCase = true) })
                assertEquals("Bearer lbxd_rotated_2", headers["Authorization"])
                TransportResponse(
                    401,
                    emptyMap(),
                    """{"code":"access-removed","error":"Device revoked by Admin"}""".toByteArray(StandardCharsets.UTF_8),
                )
            }
            assertThrows(ApiEnvelopeException::class.java) {
                kotlinx.coroutines.runBlocking {
                    transport.send(
                        TransportRequest(
                            method = "GET",
                            path = "/api/v1/inbox",
                            headers = mapOf("Cookie" to "agentbox_who=forbidden_cookie"),
                        )
                    )
                }
            }

            // org-target is completely wiped (vault, refresh token, memory token, offline cache dir), while personal-mac & org-keep survive!
            assertNull(store.findById("org-target"))
            assertNull(store.readRefreshToken("org-target"))
            assertNull(tokenManager.peekAccessTokenInMemory("org-target"))
            assertFalse(File(tmpDir, "store/org-target").exists())
            assertNotNull(store.findById("personal-mac"))
            assertNotNull(store.findById("org-keep"))
            assertEquals("rt_keep_1", store.readRefreshToken("org-keep"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `organisation sign-in atomically registers credential-slot keyId and publicKey matching PIN signing`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-org-pin-stepup").toFile()
        try {
            val vault = InMemoryKeyStoreVault()
            val store = InstallationStore(vault, File(tmpDir, "store"))
            val (bioSigner, _) = JcaP256StepUpSigner.generate("com.lumenopen.lumenbox.stepup.p256")
            val (credSigner, _) = JcaP256StepUpSigner.generate("com.lumenopen.lumenbox.stepup.cred.p256")
            var observedPolicy: StepUpSecurityPolicy? = null
            val pinOnlySigner = object : StepUpSigner {
                override val keyId: String = bioSigner.keyId
                override fun publicKeySpki(): ByteArray = bioSigner.publicKeySpki()
                override fun registrationKey(policy: StepUpSecurityPolicy): StepUpRegisteredKey {
                    observedPolicy = policy
                    return StepUpRegisteredKey(credSigner.keyId, credSigner.publicKeySpki())
                }
                override fun sign(challenge: StepUpChallenge) = credSigner.sign(challenge)
            }

            var registeredKeyId: String? = null
            var registeredPublicKey: String? = null
            val redirect = "https://lumenbox.example/oauth/callback"
            val roundTrip: suspend (String, TransportRequest, Map<String, String>) -> TransportResponse = { _, req, _ ->
                when (req.path) {
                    "/api/v1/meta" -> TransportResponse(
                        200,
                        emptyMap(),
                        """
                        {
                          "api": "1.7",
                          "server": "0.4.13",
                          "installation": {"mode": "organisation"},
                          "capabilities": ["getMeta", "listAuthProviders", "startOAuth", "exchangeOAuthCode"],
                          "preview": []
                        }
                        """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                    )
                    "/api/v1/auth/providers" -> TransportResponse(
                        200,
                        emptyMap(),
                        """{"items":[{"id":"feishu","type":"feishu","displayName":"Feishu"}]}""".toByteArray(StandardCharsets.UTF_8),
                    )
                    "/api/v1/auth/oauth/start" -> {
                        val obj = LumenBoxJson.default.parseToJsonElement(String(req.body!!, StandardCharsets.UTF_8)).jsonObject
                        val state = obj["state"]!!.jsonPrimitive.content
                        val provider = obj["provider"]!!.jsonPrimitive.content
                        TransportResponse(
                            200,
                            emptyMap(),
                            """{"authorizationUrl":"https://login.feishu.example/oauth2/auth?provider=$provider&state=$state","state":"$state","expiresAt":"2099-01-01T00:00:00Z"}"""
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    "/api/v1/auth/oauth/exchange" -> {
                        val obj = LumenBoxJson.default.parseToJsonElement(String(req.body!!, StandardCharsets.UTF_8)).jsonObject
                        registeredKeyId = obj["stepUpKeyId"]?.jsonPrimitive?.contentOrNull
                        registeredPublicKey = obj["stepUpPublicKey"]?.jsonPrimitive?.contentOrNull
                        TransportResponse(
                            200,
                            emptyMap(),
                            """
                            {
                              "status": "authenticated",
                              "tokens": {
                                "deviceId": "dev_pin_1",
                                "tokenType": "Bearer",
                                "accessToken": "at_1",
                                "expiresInSeconds": 900,
                                "accessTokenExpiresAt": "2026-11-28T10:15:00Z",
                                "refreshToken": "rt_1",
                                "refreshTokenExpiresAt": "2026-12-28T10:00:00Z",
                                "scopes": ["work:read", "work:decide", "devices:manage"]
                              },
                              "me": {
                                "id": "p_pin",
                                "name": "Pin Member",
                                "role": "member",
                                "credential": {"id": "dev_pin_1", "kind": "device", "label": "Pixel PIN", "scopes": ["work:read", "work:decide"], "createdAt": "2026-11-28T10:00:00Z", "expiresAt": "2027-11-28T10:00:00Z"}
                              }
                            }
                            """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                        )
                    }
                    else -> error("Unexpected path ${req.path}")
                }
            }
            val oauthClient = PkceOAuthClient(
                configuredRedirectUri = redirect,
                unauthenticatedRoundTrip = { base, req -> roundTrip(base, req, req.headers) },
            )
            val tokenManager = OrganisationTokenManager(
                store = store,
                vault = vault,
                lockDirectory = File(tmpDir, "locks"),
                refreshRoundTrip = { base, req -> roundTrip(base, req, req.headers) },
            )
            val coordinator = OrganisationSessionCoordinator(
                store = store,
                vault = vault,
                oauthClient = oauthClient,
                tokenManager = tokenManager,
                stepUpSigner = pinOnlySigner,
                authenticatedRoundTrip = roundTrip,
            )

            coordinator.discoverProviders("https://corp.lumenbox.example")
            val ready = coordinator.onboardingState.value as OrganisationOnboardingState.ProvidersReady
            val authUrl = coordinator.beginCustomTabsSignIn(ready.discovery, "feishu")
            val state = authUrl.substringAfter("state=")
            val outcome = coordinator.handleOAuthCallback(
                "$redirect?code=code_pin&state=${URLEncoder.encode(state, "UTF-8")}",
                deviceName = "Pixel PIN",
            )
            assertTrue(outcome is OAuthExchangeOutcome.Authenticated)
            assertEquals(StepUpSecurityPolicy.ORGANISATION_DEFAULT, observedPolicy)
            assertEquals(credSigner.keyId, registeredKeyId)
            val connId = coordinator.deriveOrganisationConnectionId("https://corp.lumenbox.example")
            assertEquals(credSigner.keyId, coordinator.registeredStepUpKeyId(connId))

            val registeredPub = StepUpVerifier.publicKeyFromSpki(Base64.getUrlDecoder().decode(registeredPublicKey!!))
            val challenge = StepUpChallenge(deviceId = "dev_pin_1", itemId = "outbox:dr_1", decision = "approve")
            val proof = credSigner.sign(challenge)
            assertEquals(registeredKeyId, proof.keyId)
            assertTrue(StepUpVerifier.verify(registeredPub, challenge, proof))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
