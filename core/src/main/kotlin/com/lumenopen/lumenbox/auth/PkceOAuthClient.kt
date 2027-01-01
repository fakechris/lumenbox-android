package com.lumenopen.lumenbox.auth

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.DeviceSignInWait
import com.lumenopen.lumenbox.contract.InstallationMode
import com.lumenopen.lumenbox.contract.JoinCheckRequest
import com.lumenopen.lumenbox.contract.JoinWaitOffer
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.contract.PairingCodeDescription
import com.lumenopen.lumenbox.contract.PairingCodeDescriptionRequest
import com.lumenopen.lumenbox.contract.installationMode
import com.lumenopen.lumenbox.generated.models.AuthProviderList
import com.lumenopen.lumenbox.generated.models.DevicePairing
import com.lumenopen.lumenbox.generated.models.DeviceSignIn
import com.lumenopen.lumenbox.generated.models.Meta
import com.lumenopen.lumenbox.generated.models.OAuthExchange
import com.lumenopen.lumenbox.generated.models.OAuthStart
import com.lumenopen.lumenbox.generated.models.OAuthStarted
import com.lumenopen.lumenbox.pairing.PairingCodeAnswer
import com.lumenopen.lumenbox.transport.TransportRequest
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64

/**
 * Why an organisation sign-in step failed, one case for each sentence a person may need to read
 * (`INV-2764`). Core names the kind; the words a person reads live in the app's resources.
 */
enum class AuthProblem {
    /** 请输入组织服务器地址（https://...） */
    EMPTY_SERVER_ADDRESS,
    /** 服务器地址格式无效：… */
    MALFORMED_SERVER_ADDRESS,
    /** 缺少协议头 https:// */
    SERVER_ADDRESS_MISSING_SCHEME,
    /** 缺少有效域名或主机名 */
    SERVER_ADDRESS_MISSING_HOST,
    /** 组织服务器地址不得携带凭据、查询参数或 #fragment */
    SERVER_ADDRESS_WITH_CREDENTIALS,
    /** 企业组织服务器必须使用 HTTPS */
    HTTPS_REQUIRED,
    /** 该地址不是企业组织服务器（当前模式：…），个人 Mac 请使用扫码配对。 */
    NOT_ORGANISATION_SERVER,
    /** 该组织服务器尚未启用钉钉或飞书登录渠道。 */
    NO_OAUTH_PROVIDERS,
    /** 服务端返回的授权地址无效 */
    INVALID_AUTH_URL,
    /** OAuth 授权地址必须使用 HTTPS */
    AUTH_URL_NOT_HTTPS,
    OAUTH_REDIRECT_NOT_CONFIGURED,
    /** 无效的 OAuth 回调地址 */
    INVALID_OAUTH_CALLBACK,
    /** 非预期的 OAuth 回调路径：… */
    UNEXPECTED_OAUTH_CALLBACK_PATH,
    /** 登录会话已超时，请重新发起企业登录。 */
    PKCE_EXPIRED,
    /** 企业授权未完成：… */
    OAUTH_DENIED,
    /** 安全校验失败：OAuth state 不匹配，已拒绝登录。 */
    OAUTH_STATE_MISMATCH,
    /** OAuth 回调缺少授权码 code */
    OAUTH_MISSING_CODE,
    /** 服务端返回了本客户端不认识的登录状态（…），请更新 App。 */
    UNKNOWN_SIGN_IN_STATUS,
    /** 登录应答缺少 tokens */
    EXCHANGE_RESPONSE_MISSING_TOKENS,
    /** 请求失败（HTTP …） */
    REQUEST_FAILED_HTTP,
    /** 组织连接不存在或已被远程擦除 */
    CONNECTION_MISSING,
    /** 缺少设备刷新凭据，请重新登录 */
    MISSING_REFRESH_TOKEN,
    /** 刷新设备令牌被拒绝（HTTP 401） */
    REFRESH_DENIED_HTTP,
    /** 刷新设备令牌失败（HTTP …） */
    REFRESH_FAILED_HTTP,
    /** 刷新响应缺少 accessToken */
    REFRESH_RESPONSE_MISSING_ACCESS_TOKEN,
    /** 刷新响应缺少 refreshToken */
    REFRESH_RESPONSE_MISSING_REFRESH_TOKEN,
    /** 登录请求已失效，请重新开始。 */
    NO_PENDING_SIGN_IN,
}

/**
 * A sign-in step that failed, carrying its [AuthProblem] and the structured detail the words may fill
 * (`INV-2764`). [RuntimeException.message] is for logs and tests: short English, the reason's name.
 */
class OrganisationAuthException(
    val problem: AuthProblem,
    val argument: String? = null,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
    message: String = "auth: ${problem.name}",
) : RuntimeException(message, cause)

enum class OAuthProviderKind(val wireName: String) {
    DINGTALK("dingtalk"),
    FEISHU("feishu");

    companion object {
        fun fromWire(raw: String): OpenEnum<OAuthProviderKind> {
            val match = entries.firstOrNull { it.wireName.equals(raw, ignoreCase = true) }
            return if (match != null) OpenEnum.Known(match, raw) else OpenEnum.Other(raw)
        }
    }
}

object OAuthProviderKindOpenSerializer : KSerializer<OpenEnum<OAuthProviderKind>> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("OpenEnum.OAuthProviderKind", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): OpenEnum<OAuthProviderKind> =
        OAuthProviderKind.fromWire(decoder.decodeString())

    override fun serialize(encoder: Encoder, value: OpenEnum<OAuthProviderKind>) {
        encoder.encodeString(value.rawValue)
    }
}

/**
 * A sign-in channel (`AuthProvider`): what the server names it and which vendor it is. The name a person
 * reads when the server sent none is the app's word for the vendor (`INV-2764`), not core's.
 */
@Serializable
data class OAuthProviderDescriptor(
    /** What `POST /api/v1/auth/oauth/start` names as `provider`. */
    val id: String,
    /** Which vendor; one this client does not know arrives as itself. */
    @Serializable(with = OAuthProviderKindOpenSerializer::class)
    val type: OpenEnum<OAuthProviderKind>,
    val displayName: String? = null,
)

/** An organisation's server as a phone sees it before signing in. */
data class OrganisationServerDiscovery(
    val normalizedOrigin: String,
    val meta: Meta,
    val providers: List<OAuthProviderDescriptor>,
)

@Serializable
data class PendingPkceSession(
    val normalizedOrigin: String,
    val organisationDisplayName: String,
    val redactLockScreenNotifications: Boolean,
    val providerId: String,
    val redirectUri: String,
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val authorizationUrl: String,
    val createdAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
)

internal fun organisationDeviceConnectionId(deviceId: String): String = "conn_$deviceId"

sealed interface OAuthExchangeOutcome {
    data class Authenticated(
        val connId: String,
        val deviceId: String,
        val accessToken: String,
        val expiresInSeconds: Long,
        val refreshToken: String,
        val scopes: List<String>,
        val principalName: String?,
    ) : OAuthExchangeOutcome

    /** Returned when a directory user signs in before an Admin activates them (`docs/109 §2`, `docs/110 §4.1`). */
    data class AskedToJoin(
        val organisationName: String,
        /** The server's own sentence, when it sent one; when it did not, the app has the words (`INV-2764`). */
        val message: String? = null,
        /** What this phone asks with while the person waits; null from a server of before client API 1.37. */
        val wait: JoinWaitOffer? = null,
    ) : OAuthExchangeOutcome
}

data class ParsedOAuthCallback(
    val code: String?,
    val state: String?,
    val error: String?,
    val errorDescription: String?,
)

private val oauthResponseParameters = setOf("code", "state", "error", "error_description")

private data class OAuthRedirectAddress(val scheme: String, val host: String, val port: Int, val path: String)

private fun oauthRedirectAddress(raw: String, allowQuery: Boolean): OAuthRedirectAddress? {
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.rawUserInfo != null || uri.rawFragment != null || (!allowQuery && uri.rawQuery != null)) return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val path = uri.rawPath?.takeIf { it.startsWith('/') } ?: return null
    val port = when (scheme) {
        "https" -> if (uri.port == -1) 443 else uri.port.takeIf { it in 1..65535 } ?: return null
        "lumenbox" -> if (host == "oauth" && path == "/callback" && uri.port == -1) -1 else return null
        else -> return null
    }
    // java.net.URI accepts an empty port; it is not a canonical app address.
    if (uri.rawAuthority.endsWith(':')) return null
    return OAuthRedirectAddress(scheme, host, port, path)
}

fun matchesOAuthCallbackAddress(callbackUri: String, redirectUri: String): Boolean {
    val expected = oauthRedirectAddress(redirectUri, allowQuery = false) ?: return false
    return oauthRedirectAddress(callbackUri, allowQuery = true) == expected
}

/**
 * RFC 7636 OAuth 2.0 Authorization Code + PKCE (`S256`) client for DingTalk and Feishu organisation sign-in
 * (`docs/106 §4.2–4.3`, `docs/110 §4.1`, INV-2255).
 */
object PkceGenerator {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    /** 32 random bytes -> 43-char URL-safe unpadded base64 verifier (RFC 7636 §4.1: 43..128 chars). */
    fun generateCodeVerifier(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        return encoder.encodeToString(bytes)
    }

    /** `BASE64URL-ENCODE(SHA256(ASCII(code_verifier)))` per RFC 7636 §4.2. */
    fun computeS256Challenge(codeVerifier: String): String {
        require(codeVerifier.length in 43..128) { "PKCE code_verifier must be 43..128 characters" }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(StandardCharsets.US_ASCII))
        return encoder.encodeToString(digest)
    }

    fun generateStateNonce(): String {
        val bytes = ByteArray(24).also { random.nextBytes(it) }
        return encoder.encodeToString(bytes)
    }
}

class PkceOAuthClient(
    private val unauthenticatedRoundTrip: suspend (baseOrigin: String, request: TransportRequest) -> TransportResponse,
    private val allowLoopbackHttpForTests: Boolean = false,
    private val configuredRedirectUri: String? = null,
) {
    companion object {
        const val PKCE_SESSION_TTL_MILLIS = 10L * 60L * 1_000L

        /** `Meta.capabilities`: the server answers `POST /auth/pair/describe`. */
        private const val DESCRIBES_CODES = "describePairingCode"
    }

    private val b64UrlEncoder = Base64.getUrlEncoder().withoutPadding()

    fun normalizeOrganisationOrigin(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            throw OrganisationAuthException(AuthProblem.EMPTY_SERVER_ADDRESS)
        }
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            throw OrganisationAuthException(AuthProblem.MALFORMED_SERVER_ADDRESS, argument = trimmed, cause = e)
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw OrganisationAuthException(AuthProblem.SERVER_ADDRESS_MISSING_SCHEME)
        val host = uri.host?.lowercase()
            ?: throw OrganisationAuthException(AuthProblem.SERVER_ADDRESS_MISSING_HOST)
        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
        if (scheme != "https" && !(allowLoopbackHttpForTests && scheme == "http" && isLoopback)) {
            throw OrganisationAuthException(AuthProblem.HTTPS_REQUIRED)
        }
        if (!uri.userInfo.isNullOrEmpty() || !uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
            throw OrganisationAuthException(AuthProblem.SERVER_ADDRESS_WITH_CREDENTIALS)
        }
        val portSuffix = if (uri.port > 0 && !((scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80))) {
            ":${uri.port}"
        } else {
            ""
        }
        return "$scheme://$host$portSuffix"
    }

    /**
     * Reads `GET /api/v1/meta` and `GET /api/v1/auth/providers` to verify an organisation installation
     * and discover configured DingTalk / Feishu OAuth channels.
     */
    suspend fun discoverServer(rawServerUrl: String): OrganisationServerDiscovery {
        val origin = normalizeOrganisationOrigin(rawServerUrl)
        val meta = readOrganisationMeta(origin)

        val providersRes = unauthenticatedRoundTrip(
            origin,
            TransportRequest(
                method = "GET",
                path = "/api/v1/auth/providers",
                headers = mapOf("Accept" to "application/json"),
            ),
        )
        throwIfErrorResponse(providersRes)
        // `AuthProviderList { items: [{ id, type, displayName }] }`: the channel's id is what the
        // sign-in names, its type is the vendor. The two are not the same thing.
        val providers = LumenBoxJson.default.decodeFromString(
            AuthProviderList.serializer(),
            String(providersRes.body, StandardCharsets.UTF_8),
        ).items.map { channel ->
            OAuthProviderDescriptor(
                id = channel.id,
                type = OAuthProviderKind.fromWire(channel.type),
                displayName = channel.displayName,
            )
        }
        if (providers.isEmpty()) {
            throw OrganisationAuthException(AuthProblem.NO_OAUTH_PROVIDERS)
        }
        return OrganisationServerDiscovery(
            normalizedOrigin = origin,
            meta = meta,
            providers = providers,
        )
    }

    suspend fun startPkceAuthorization(
        discovery: OrganisationServerDiscovery,
        providerId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PendingPkceSession {
        val redirectUri = configuredRedirectUri
        if (redirectUri == null || oauthRedirectAddress(redirectUri, allowQuery = false) == null) {
            throw OrganisationAuthException(AuthProblem.OAUTH_REDIRECT_NOT_CONFIGURED)
        }
        val verifier = PkceGenerator.generateCodeVerifier()
        val challenge = PkceGenerator.computeS256Challenge(verifier)
        val state = PkceGenerator.generateStateNonce()
        val bodyBytes = LumenBoxJson.default.encodeToString(
            OAuthStart.serializer(),
            OAuthStart(
                provider = providerId,
                redirectUri = redirectUri,
                codeChallenge = challenge,
                codeChallengeMethod = "S256",
                state = state,
            ),
        ).toByteArray(StandardCharsets.UTF_8)

        val res = unauthenticatedRoundTrip(
            discovery.normalizedOrigin,
            TransportRequest(
                method = "POST",
                path = "/api/v1/auth/oauth/start",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = bodyBytes,
            ),
        )
        throwIfErrorResponse(res)
        val start = LumenBoxJson.default.decodeFromString(
            OAuthStarted.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        val authUri = runCatching { URI(start.authorizationUrl) }.getOrNull()
            ?: throw OrganisationAuthException(AuthProblem.INVALID_AUTH_URL)
        val scheme = authUri.scheme?.lowercase()
        if (scheme != "https" && !(allowLoopbackHttpForTests && scheme == "http")) {
            throw OrganisationAuthException(AuthProblem.AUTH_URL_NOT_HTTPS)
        }
        val effectiveState = start.state?.takeIf { it.isNotBlank() } ?: state
        // The contract's `Installation` names the mode and nothing else; the origin's host is the name.
        val displayName = URI(discovery.normalizedOrigin).host ?: discovery.normalizedOrigin
        // `OAuthStarted.expiresAt`: when this sign-in can no longer be finished (ten minutes).
        val expiresAt = runCatching { start.expiresAt.toInstant().toEpochMilli() }.getOrNull()
            ?: (nowEpochMillis + PKCE_SESSION_TTL_MILLIS)

        return PendingPkceSession(
            normalizedOrigin = discovery.normalizedOrigin,
            organisationDisplayName = displayName,
            redactLockScreenNotifications = false,
            providerId = providerId,
            redirectUri = redirectUri,
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = effectiveState,
            authorizationUrl = start.authorizationUrl,
            createdAtEpochMillis = nowEpochMillis,
            expiresAtEpochMillis = expiresAt,
        )
    }

    fun parseCallbackUri(callbackUriString: String, redirectUri: String): ParsedOAuthCallback {
        val uri = runCatching { URI(callbackUriString) }.getOrNull()
            ?: throw OrganisationAuthException(AuthProblem.INVALID_OAUTH_CALLBACK)
        if (!matchesOAuthCallbackAddress(callbackUriString, redirectUri)) {
            throw OrganisationAuthException(AuthProblem.UNEXPECTED_OAUTH_CALLBACK_PATH)
        }
        val params = LinkedHashMap<String, String>()
        val rawQuery = uri.rawQuery.orEmpty()
        for (part in rawQuery.split("&")) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            if (idx <= 0) throw OrganisationAuthException(AuthProblem.INVALID_OAUTH_CALLBACK)
            val k = URLDecoder.decode(part.substring(0, idx), StandardCharsets.UTF_8.name())
            val v = URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8.name())
            if (k !in oauthResponseParameters || params.putIfAbsent(k, v) != null) {
                throw OrganisationAuthException(AuthProblem.INVALID_OAUTH_CALLBACK)
            }
        }
        if ("code" in params && "error" in params) throw OrganisationAuthException(AuthProblem.INVALID_OAUTH_CALLBACK)
        return ParsedOAuthCallback(
            code = params["code"],
            state = params["state"],
            error = params["error"],
            errorDescription = params["error_description"],
        )
    }

    /**
     * Validates callback `state` + TTL, exchanges the authorization code + `codeVerifier` for a
     * rotating device credential (registering the hardware step-up SPKI public key when available),
     * and distinguishes active members from `asked_to_join` pending activation (`docs/109 §2`).
     */
    suspend fun completePkceCallback(
        pending: PendingPkceSession,
        callbackUriString: String,
        deviceName: String,
        stepUpKeyId: String? = null,
        stepUpPublicKeySpki: ByteArray? = null,
        idempotencyKey: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): OAuthExchangeOutcome {
        if (nowEpochMillis > pending.expiresAtEpochMillis) {
            throw OrganisationAuthException(AuthProblem.PKCE_EXPIRED)
        }
        val callback = parseCallbackUri(callbackUriString, pending.redirectUri)
        val gotState = callback.state
        if (gotState.isNullOrBlank() || !constantTimeEquals(pending.state, gotState)) {
            throw OrganisationAuthException(AuthProblem.OAUTH_STATE_MISMATCH)
        }
        if (!callback.error.isNullOrBlank()) {
            throw OrganisationAuthException(AuthProblem.OAUTH_DENIED)
        }
        val code = callback.code?.takeIf { it.isNotBlank() }
            ?: throw OrganisationAuthException(AuthProblem.OAUTH_MISSING_CODE)

        val reqPayload = OAuthExchange(
            provider = pending.providerId,
            code = code,
            codeVerifier = pending.codeVerifier,
            redirectUri = pending.redirectUri,
            deviceName = deviceName,
            platform = "android",
            // The device's step-up key, registered with the credential (docs/110 §4.4): SPKI DER, base64url.
            stepUpKeyId = stepUpKeyId,
            stepUpPublicKey = stepUpPublicKeySpki?.let { b64UrlEncoder.encodeToString(it) },
        )
        val bodyBytes = LumenBoxJson.default.encodeToString(OAuthExchange.serializer(), reqPayload)
            .toByteArray(StandardCharsets.UTF_8)

        val res = unauthenticatedRoundTrip(
            pending.normalizedOrigin,
            TransportRequest(
                method = "POST",
                path = "/api/v1/auth/oauth/exchange",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = bodyBytes,
                idempotencyKey = idempotencyKey,
            ),
        )
        throwIfErrorResponse(res)
        return signInOutcome(res, pending.organisationDisplayName)
    }

    /** Checks that [origin] answers as an organisation's server (`GET /api/v1/meta`). Spends nothing. */
    suspend fun readOrganisationMeta(origin: String): Meta {
        val metaRes = unauthenticatedRoundTrip(
            origin,
            TransportRequest(
                method = "GET",
                path = "/api/v1/meta",
                headers = mapOf("Accept" to "application/json"),
            ),
        )
        throwIfErrorResponse(metaRes)
        val meta = LumenBoxJson.default.decodeFromString(
            Meta.serializer(),
            String(metaRes.body, StandardCharsets.UTF_8),
        )
        val mode = meta.installationMode
        if (mode is OpenEnum.Known && mode.value != InstallationMode.ORGANISATION) {
            throw OrganisationAuthException(AuthProblem.NOT_ORGANISATION_SERVER, argument = mode.rawValue)
        }
        return meta
    }

    /**
     * What a sign-in code this server showed is, without spending it (`POST /api/v1/auth/pair/describe`). A
     * server from before API 1.36 is not asked, and its code is confirmed without the account's name.
     */
    suspend fun describePairingCode(rawServerUrl: String, code: String): PairingCodeAnswer {
        val origin = normalizeOrganisationOrigin(rawServerUrl)
        val meta = readOrganisationMeta(origin)
        if (meta.installationMode !is OpenEnum.Known) {
            throw OrganisationAuthException(AuthProblem.NOT_ORGANISATION_SERVER, argument = meta.installation.mode)
        }
        if (DESCRIBES_CODES !in meta.capabilities) {
            return PairingCodeAnswer.NOT_SAID.copy(installation = meta.installation.name?.takeIf { it.isNotBlank() })
        }
        val res = unauthenticatedRoundTrip(
            origin,
            TransportRequest(
                method = "POST",
                path = "/api/v1/auth/pair/describe",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = LumenBoxJson.default.encodeToString(
                    PairingCodeDescriptionRequest.serializer(), PairingCodeDescriptionRequest(code),
                ).toByteArray(StandardCharsets.UTF_8),
                idempotencyKey = null,
                readTimeoutMillis = 10_000,
            ),
        )
        throwIfErrorResponse(res)
        return PairingCodeAnswer.of(
            LumenBoxJson.default.decodeFromString(
                PairingCodeDescription.serializer(), String(res.body, StandardCharsets.UTF_8),
            ),
        )
    }

    /**
     * Signs this phone in with the one-time code a signed-in page showed (`POST /api/v1/auth/pair`): no
     * browser and no channel. The server alone says whether the code still works. [idempotencyKey] makes
     * a repeat after a lost answer the same request, not a second use of the code.
     */
    suspend fun completePairing(
        origin: String,
        organisationName: String,
        code: String,
        deviceName: String,
        stepUpKeyId: String? = null,
        stepUpPublicKeySpki: ByteArray? = null,
        idempotencyKey: String,
    ): OAuthExchangeOutcome {
        val bodyBytes = LumenBoxJson.default.encodeToString(
            DevicePairing.serializer(),
            DevicePairing(
                code = code,
                deviceName = deviceName,
                platform = "android",
                stepUpKeyId = stepUpKeyId,
                stepUpPublicKey = stepUpPublicKeySpki?.let { b64UrlEncoder.encodeToString(it) },
            ),
        ).toByteArray(StandardCharsets.UTF_8)
        val res = unauthenticatedRoundTrip(
            origin,
            TransportRequest(
                method = "POST",
                path = "/api/v1/auth/pair",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = bodyBytes,
                idempotencyKey = idempotencyKey,
                // The server repeats a lost answer for 30 seconds: give up early enough to ask for it again.
                readTimeoutMillis = 10_000,
            ),
        )
        throwIfErrorResponse(res)
        return signInOutcome(res, organisationName)
    }

    /**
     * Whether the person this phone waits for was let in (`POST /api/v1/auth/join/check`): still asked, or
     * signed in, which spends the wait. [idempotencyKey] makes a repeat after a lost answer the same question.
     */
    suspend fun checkJoin(
        origin: String,
        organisationName: String,
        waitToken: String,
        deviceName: String,
        stepUpKeyId: String? = null,
        stepUpPublicKeySpki: ByteArray? = null,
        idempotencyKey: String,
    ): OAuthExchangeOutcome {
        val body = JoinCheckRequest(
            waitToken = waitToken,
            deviceName = deviceName,
            platform = "android",
            stepUpKeyId = stepUpKeyId,
            stepUpPublicKey = stepUpPublicKeySpki?.let { b64UrlEncoder.encodeToString(it) },
        )
        val res = unauthenticatedRoundTrip(
            origin,
            TransportRequest(
                method = "POST",
                path = "/api/v1/auth/join/check",
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = LumenBoxJson.default.encodeToString(JoinCheckRequest.serializer(), body).toByteArray(StandardCharsets.UTF_8),
                idempotencyKey = idempotencyKey,
                readTimeoutMillis = 10_000,
            ),
        )
        throwIfErrorResponse(res)
        return signInOutcome(res, organisationName)
    }

    private fun signInOutcome(res: TransportResponse, organisationName: String): OAuthExchangeOutcome {
        // `DeviceSignIn`: `authenticated` carries `tokens` and `me`; `asked_to_join` carries `message` and no credential.
        val body = String(res.body, StandardCharsets.UTF_8)
        val signIn = LumenBoxJson.default.decodeFromString(DeviceSignIn.serializer(), body)
        when (signIn.status) {
            "asked_to_join" -> return OAuthExchangeOutcome.AskedToJoin(
                organisationName = organisationName,
                message = signIn.message,
                wait = LumenBoxJson.default.decodeFromString(DeviceSignInWait.serializer(), body).wait,
            )
            "authenticated" -> Unit
            else -> throw OrganisationAuthException(
                AuthProblem.UNKNOWN_SIGN_IN_STATUS,
                argument = signIn.status,
            )
        }
        val tokens = signIn.tokens
            ?: throw OrganisationAuthException(AuthProblem.EXCHANGE_RESPONSE_MISSING_TOKENS)
        return OAuthExchangeOutcome.Authenticated(
            connId = organisationDeviceConnectionId(tokens.deviceId),
            deviceId = tokens.deviceId,
            accessToken = tokens.accessToken,
            expiresInSeconds = tokens.expiresInSeconds.toLong(),
            refreshToken = tokens.refreshToken,
            scopes = tokens.scopes,
            principalName = signIn.me?.name,
        )
    }

    private fun throwIfErrorResponse(res: TransportResponse) {
        if (res.statusCode in 200..299) return
        val bodyStr = String(res.body, StandardCharsets.UTF_8)
        val env = runCatching {
            LumenBoxJson.default.decodeFromString(ApiErrorEnvelope.serializer(), bodyStr)
        }.getOrNull()
        if (env != null) {
            throw ApiEnvelopeException(res.statusCode, env)
        }
        throw OrganisationAuthException(AuthProblem.REQUEST_FAILED_HTTP, httpStatus = res.statusCode)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8),
        )
}
