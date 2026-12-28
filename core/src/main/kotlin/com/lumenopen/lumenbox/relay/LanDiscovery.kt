package com.lumenopen.lumenbox.relay

import java.net.URI

/**
 * Discovers personal LumenBox hosts advertising `_lumenbox._tcp` on the local network (`docs/110 §3.1`).
 * Implemented in `:app` using Android's `NsdManager`, and injectable in `:core` tests.
 */
data class DiscoveredLanEndpoint(
    val serviceName: String,
    val routeId: String?,
    val wsUrl: String,
)

object LanDirectPath {
    const val DEFAULT_PATH = "/direct"

    fun fromTxtRecord(raw: String?): String {
        val candidate = raw?.trim().orEmpty()
        return if (candidate.startsWith("/")) candidate else DEFAULT_PATH
    }
}

/**
 * Validates that a direct candidate WebSocket URL targets only a private LAN, Tailscale/MagicDNS,
 * or `.local` address — never a public IP or arbitrary internet domain.
 */
object DirectCandidateValidator {
    fun isAllowedDirectCandidate(rawUrl: String, allowLoopback: Boolean = false): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "ws" && scheme != "wss") return false
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        if (!path.startsWith("/")) return false
        val port = if (uri.port != -1) uri.port else if (scheme == "wss") 443 else 80
        if (port !in 1..65535) return false

        val rawHost = uri.host?.lowercase()?.trim() ?: return false
        val hostNoBrackets = rawHost.removePrefix("[").removeSuffix("]")
        val host = hostNoBrackets.substringBefore('%')
        if (host.isEmpty()) return false

        if (isPrivateOrTailscaleIpv4(host) || isPrivateIpv6Ula(host)) return true
        if ((host.endsWith(".local") || host.endsWith(".ts.net")) && isValidHostname(host)) return true
        if (allowLoopback && (host == "localhost" || host == "::1" || host.startsWith("127."))) return true
        return false
    }

    private fun isValidHostname(host: String): Boolean {
        if (host.startsWith(".") || host.endsWith(".") || host.length > 253) return false
        return host.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }
    }

    private fun isPrivateOrTailscaleIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return false
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return false
        }
        val a = octets[0]
        val b = octets[1]
        if (a == 10) return true                          // 10.0.0.0/8
        if (a == 172 && b in 16..31) return true          // 172.16.0.0/12
        if (a == 192 && b == 168) return true             // 192.168.0.0/16
        if (a == 100 && b in 64..127) return true         // 100.64.0.0/10 (Tailscale CGNAT)
        return false
    }

    private fun isPrivateIpv6Ula(host: String): Boolean {
        if (!host.contains(':')) return false
        val firstGroup = host.substringBefore(':')
        if (firstGroup.isEmpty() || firstGroup.length > 4) return false
        val value = firstGroup.toIntOrNull(16) ?: return false
        return (value and 0xFE00) == 0xFC00               // fc00::/7
    }
}

fun interface LanDiscoveryProvider {
    suspend fun discoverDirectEndpoints(routeId: String?, timeoutMillis: Long): List<DiscoveredLanEndpoint>

    companion object {
        const val SERVICE_TYPE = "_lumenbox._tcp."
        val NONE = LanDiscoveryProvider { _, _ -> emptyList() }
    }
}
