package com.lumenopen.lumenbox.auth

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.InstallationMode
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.contract.installationMode
import com.lumenopen.lumenbox.generated.models.AuthProviderList
import com.lumenopen.lumenbox.generated.models.DeviceSignIn
import com.lumenopen.lumenbox.generated.models.Meta
import com.lumenopen.lumenbox.generated.models.OAuthExchange
import com.lumenopen.lumenbox.generated.models.OAuthStart
import com.lumenopen.lumenbox.generated.models.OAuthStarted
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

class OrganisationAuthException(val code: String, message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

enum class OAuthProviderKind(val wireName: String, val displayLabel: String) {
    DINGTALK("dingtalk", "钉钉"),
    FEISHU("feishu", "飞书");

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

/** A sign-in channel (`AuthProvider`): what the server names, which vendor it is, and its name for a person. */
@Serializable
data class OAuthProviderDescriptor(
    /** What `POST /api/v1/auth/oauth/start` names as `provider`. */
    val id: String,
    /** Which vendor; one this client does not know arrives as itself. */
    @Serializable(with = OAuthProviderKindOpenSerializer::class)
    val type: OpenEnum<OAuthProviderKind>,
    val displayName: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: when (val k = type) {
            is OpenEnum.Known -> k.value.displayLabel
            is OpenEnum.Other -> k.rawValue
        }
}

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
    val providerLabel: String,
    val redirectUri: String,
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val authorizationUrl: String,
    val createdAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
)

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
        val message: String,
        val requestId: String? = null,
    ) : OAuthExchangeOutcome
}

data class ParsedOAuthCallback(
    val code: String?,
    val state: String?,
    val error: String?,
    val errorDescription: String?,
)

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
) {
    companion object {
        const val DEFAULT_REDIRECT_URI = "lumenbox://oauth/callback"
        const val PKCE_SESSION_TTL_MILLIS = 10L * 60L * 1_000L
    }

    private val b64UrlEncoder = Base64.getUrlEncoder().withoutPadding()

    fun normalizeOrganisationOrigin(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            throw OrganisationAuthException("invalid_origin", "请输入组织服务器地址（https://...）")
        }
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            throw OrganisationAuthException("invalid_origin", "服务器地址格式无效：$trimmed", e)
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw OrganisationAuthException("invalid_origin", "缺少协议头 https://")
        val host = uri.host?.lowercase()
            ?: throw OrganisationAuthException("invalid_origin", "缺少有效域名或主机名")
        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1"
        if (scheme != "https" && !(allowLoopbackHttpForTests && scheme == "http" && isLoopback)) {
            throw OrganisationAuthException("https_required", "企业组织服务器必须使用 HTTPS（docs/106 §5 R1）")
        }
        if (!uri.userInfo.isNullOrEmpty() || !uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()) {
            throw OrganisationAuthException("invalid_origin", "组织服务器地址不得携带凭据、查询参数或 #fragment")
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
            throw OrganisationAuthException(
                "not_organisation_server",
                "该地址不是企业组织服务器（当前模式：${mode.rawValue}），个人 Mac 请使用扫码配对。",
            )
        }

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
            throw OrganisationAuthException(
                "no_oauth_providers",
                "该组织服务器尚未启用钉钉或飞书登录渠道。",
            )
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
        redirectUri: String = DEFAULT_REDIRECT_URI,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): PendingPkceSession {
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
            ?: throw OrganisationAuthException("invalid_auth_url", "服务端返回的授权地址无效")
        val scheme = authUri.scheme?.lowercase()
        if (scheme != "https" && !(allowLoopbackHttpForTests && scheme == "http")) {
            throw OrganisationAuthException("invalid_auth_url", "OAuth 授权地址必须使用 HTTPS")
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
            providerLabel = discovery.providers.firstOrNull { it.id == providerId }?.label ?: providerId,
            redirectUri = redirectUri,
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = effectiveState,
            authorizationUrl = start.authorizationUrl,
            createdAtEpochMillis = nowEpochMillis,
            expiresAtEpochMillis = expiresAt,
        )
    }

    fun parseCallbackUri(callbackUriString: String): ParsedOAuthCallback {
        val uri = try {
            URI(callbackUriString.trim())
        } catch (e: Exception) {
            throw OrganisationAuthException("invalid_oauth_callback", "无效的 OAuth 回调地址", e)
        }
        if (uri.scheme != "lumenbox" || uri.host != "oauth" || uri.path != "/callback") {
            throw OrganisationAuthException("invalid_oauth_callback", "非预期的 OAuth 回调路径：$callbackUriString")
        }
        val params = LinkedHashMap<String, String>()
        val rawQuery = uri.rawQuery.orEmpty()
        for (part in rawQuery.split("&")) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val k = URLDecoder.decode(part.substring(0, idx), StandardCharsets.UTF_8.name())
            val v = URLDecoder.decode(part.substring(idx + 1), StandardCharsets.UTF_8.name())
            params.putIfAbsent(k, v)
        }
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
            throw OrganisationAuthException("pkce_expired", "登录会话已超时，请重新发起企业登录。")
        }
        val callback = parseCallbackUri(callbackUriString)
        if (!callback.error.isNullOrBlank()) {
            val detail = callback.errorDescription?.takeIf { it.isNotBlank() } ?: callback.error
            throw OrganisationAuthException("oauth_denied", "企业授权未完成：$detail")
        }
        val gotState = callback.state
        if (gotState.isNullOrBlank() || !constantTimeEquals(pending.state, gotState)) {
            throw OrganisationAuthException("oauth_state_mismatch", "安全校验失败：OAuth state 不匹配，已拒绝登录。")
        }
        val code = callback.code?.takeIf { it.isNotBlank() }
            ?: throw OrganisationAuthException("oauth_missing_code", "OAuth 回调缺少授权码 code")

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

        // `DeviceSignIn`: `authenticated` carries `tokens` and `me`; `asked_to_join` carries `message` and no credential.
        val signIn = LumenBoxJson.default.decodeFromString(
            DeviceSignIn.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        when (signIn.status) {
            "asked_to_join" -> return OAuthExchangeOutcome.AskedToJoin(
                organisationName = pending.organisationDisplayName,
                message = signIn.message ?: "已向组织管理员提交激活申请，审批通过后即可使用。",
            )
            "authenticated" -> Unit
            else -> throw OrganisationAuthException(
                "unheard_of_sign_in_status",
                "服务端返回了本客户端不认识的登录状态（${signIn.status}），请更新 App。",
            )
        }
        val tokens = signIn.tokens
            ?: throw OrganisationAuthException("invalid_exchange_response", "登录应答缺少 tokens")
        return OAuthExchangeOutcome.Authenticated(
            connId = "conn_${tokens.deviceId}",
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
        throw OrganisationAuthException("http_${res.statusCode}", "请求失败（HTTP ${res.statusCode}）")
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8),
        )
}
