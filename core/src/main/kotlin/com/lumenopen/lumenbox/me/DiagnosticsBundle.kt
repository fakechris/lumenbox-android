package com.lumenopen.lumenbox.me

import java.time.OffsetDateTime

import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.push.PushNotificationLevel
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationPresence
import com.lumenopen.lumenbox.storage.InstallationStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/**
 * One installation as the diagnostics bundle may tell of it (`INV-2763`): counts, a watermark, a
 * time, and the names of states. Nothing by which anyone could tell where the installation is, who
 * it is, or what was said in it.
 */
data class InstallationDiagnostics(
    val kind: String,
    val connection: String,
    val durableSeq: Long?,
    val pendingOutboundActions: Int,
    val cachedNeedsYou: Int,
    val pushLevel: String,
    val lastSeenAt: String?,
)

/**
 * The diagnostics bundle (`INV-2763`): what each installation on this phone stands at, to be
 * exported through the system's share panel when something does not arrive. Field by field it
 * holds counts, watermarks, times and the names of states — never a credential, a host name, an
 * installation's name or id, or a word of what was said.
 */
object DiagnosticsBundle {
    private val json = Json

    /** The names the bundle may write for a value that is not a number or a time. */

    private val everyStatus: List<ConnectionStatus> = listOf(
        ConnectionStatus.Direct,
        ConnectionStatus.Relay,
        ConnectionStatus.Reconnecting,
        ConnectionStatus.MacAsleep(null),
        ConnectionStatus.Away(null),
        ConnectionStatus.Pairing,
        ConnectionStatus.SignInExpired,
        ConnectionStatus.ServerUnreachable,
        ConnectionStatus.UntrustedCertificate,
        ConnectionStatus.NotSetUp,
    )
    val kindNames: Set<String> = setOf("personal-mac", "organisation")
    /**
     * The names the bundle writes for a connection's state: one per state. [nameOf] is an
     * exhaustive `when`, so a state added later has to be named before this compiles again.
     */
    val connectionNames: Set<String> = everyStatus.map(::nameOf).toSet()
    val levelNames: Set<String> = PushNotificationLevel.entries.map { it.wireName }.toSet()

    /** Reads every installation on this phone, each into what may be told of it. */
    fun collect(
        store: InstallationStore,
        statusOf: (connection: InstallationConnection) -> ConnectionStatus,
        pushLevelOf: (connectionId: String) -> PushNotificationLevel,
    ): List<InstallationDiagnostics> = store.listConnections().map { connection ->
        val status = statusOf(connection)
        InstallationDiagnostics(
            kind = if (connection.kind == InstallationConnection.Kind.PERSONAL_MAC) "personal-mac" else "organisation",
            connection = nameOf(status),
            durableSeq = runCatching { store.openOfflineStore(connection.id).durableSeq() }.getOrNull(),
            pendingOutboundActions = runCatching { store.openOfflineStore(connection.id).pendingOutboundCount() }.getOrDefault(0),
            cachedNeedsYou = runCatching { NeedsYouInboxCoordinator.readCachedItemsOf(store, connection.id).size }.getOrDefault(0),
            pushLevel = pushLevelOf(connection.id).wireName,
            lastSeenAt = lastSeenOf(connection.presence),
        )
    }

    /** The bundle as text: one JSON object on the first line about the bundle itself, then one per installation. */
    fun text(builtAt: Instant, appVersion: String, appBuild: Int, installations: List<InstallationDiagnostics>): String {
        val header = buildJsonObject {
            put("type", "lumenbox-diagnostics")
            put("builtAt", builtAt.toString())
            put("appVersion", appVersion)
            put("appBuild", appBuild)
            put("installations", installations.size)
        }
        return (listOf(header) + installations.map { it.json() })
            .joinToString("\n") { json.encodeToString(JsonObject.serializer(), it) }
    }

    private fun InstallationDiagnostics.json(): JsonObject = buildJsonObject {
        put("kind", kind)
        put("connection", connection)
        put("durableSeq", durableSeq)
        put("pendingOutboundActions", pendingOutboundActions)
        put("cachedNeedsYou", cachedNeedsYou)
        put("pushLevel", pushLevel)
        put("lastSeenAt", lastSeenAt)
    }

    private fun lastSeenOf(presence: InstallationPresence): String? = when (presence) {
        is InstallationPresence.HostSleeping -> moment(presence.lastSeenAt)
        is InstallationPresence.Disconnected -> moment(presence.lastSeenAt)
        else -> null
    }

    /**
     * A moment as this bundle writes moments, or nothing: what a host sends as "when it was last
     * seen" is its own to send, and only a valid timestamp belongs in a bundle whose every word is
     * a number, a state's name or a time.
     */
    private fun moment(raw: String?): String? =
        raw?.let { runCatching { OffsetDateTime.parse(it).toInstant().toString() }.getOrNull() }

    private fun nameOf(status: ConnectionStatus): String = when (status) {
        ConnectionStatus.Direct -> "direct"
        ConnectionStatus.Relay -> "relay"
        ConnectionStatus.Reconnecting -> "reconnecting"
        is ConnectionStatus.MacAsleep -> "mac_asleep"
        is ConnectionStatus.Away -> "away"
        ConnectionStatus.Pairing -> "pairing"
        ConnectionStatus.SignInExpired -> "sign_in_expired"
        ConnectionStatus.ServerUnreachable -> "server_unreachable"
        ConnectionStatus.UntrustedCertificate -> "untrusted_certificate"
        ConnectionStatus.NotSetUp -> "not_set_up"
    }

    private fun snake(name: String): String =
        name.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
}
