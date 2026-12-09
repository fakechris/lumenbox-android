package com.lumenopen.lumenbox.push

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.WakeNotification
import com.lumenopen.lumenbox.conversation.isoInstant
import com.lumenopen.lumenbox.generated.models.Notification
import com.lumenopen.lumenbox.contract.WakePayload
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CancellationException
import java.nio.charset.StandardCharsets

object LumenPushToken {
    private val REGEX = Regex("^LumenPushToken\\[[0-9A-Za-z]{22}]$")
    fun isValid(token: String): Boolean = REGEX.matches(token)
}

data class DisplayedNotification(
    val notificationKey: String,
    val title: String,
    val body: String,
    val isGenericFallback: Boolean,
    val redactOnLockScreen: Boolean = false,
    val publicLockScreenTitle: String = WakeNotificationCoordinator.FALLBACK_TITLE,
    val publicLockScreenBody: String = WakeNotificationCoordinator.FALLBACK_BODY,
    val deepLinkUri: String? = null,
)

/**
 * Android two-phase Wake-Only coordinator (`docs/110 §5.3`, INV-2259):
 * unlike iOS alert pushes, an Android high-priority FCM / vendor data message displays nothing on its own.
 * [handleWakeMessage] therefore posts a generic fallback notification **immediately** upon wake,
 * then pulls `GET /api/v1/notifications/{seq}` from the authoritative Mac (`Noise_IK`) or organisation
 * server (`HTTPS`) and updates the notification in place (honouring lock-screen redaction when configured,
 * and attaching a `lumenbox://open?...` deep-link intent).
 */
class WakeNotificationCoordinator(
    private val store: InstallationStore,
    private val transportForConnection: suspend (InstallationConnection) -> ApiTransport?,
    private val fallbackBody: String = FALLBACK_BODY,
    private val postOrUpdateNotification: (DisplayedNotification) -> Unit,
) {
    companion object {
        const val FALLBACK_TITLE = "LumenBox"
        const val FALLBACK_BODY = "An item needs your attention"
    }

    suspend fun handleWakeMessage(wake: WakePayload): DisplayedNotification {
        val fallback = postFallback(wake)
        return enrich(wake) ?: fallback
    }

    fun postFallback(wake: WakePayload): DisplayedNotification {
        val connection = store.findByConnId(wake.connId)
        val initialTitle = connection?.displayName ?: FALLBACK_TITLE
        val fallbackDeepLink = LumenBoxDeepLinkRouter.buildNotificationOpenUri(
            connId = wake.connId,
            seq = wake.seq,
        )

        val fallback = DisplayedNotification(
            notificationKey = notificationKey(wake),
            title = initialTitle,
            body = fallbackBody,
            isGenericFallback = true,
            redactOnLockScreen = connection?.redactLockScreenNotifications ?: true,
            publicLockScreenTitle = initialTitle,
            publicLockScreenBody = fallbackBody,
            deepLinkUri = fallbackDeepLink,
        )
        postOrUpdateNotification(fallback)
        return fallback
    }

    suspend fun enrich(wake: WakePayload): DisplayedNotification? {
        val connection = store.findByConnId(wake.connId) ?: return null
        return try {
            val transport = transportForConnection(connection) ?: return null
            val summary = fetchWakeNotification(transport, wake.seq) ?: return null
            if (store.findByConnId(wake.connId)?.id != connection.id) return null
            val richDeepLink = LumenBoxDeepLinkRouter.buildNotificationOpenUri(
                connId = wake.connId,
                seq = wake.seq,
                inboxId = summary.inboxId,
                conversationId = null,
                workId = summary.workId,
            )
            val updated = if (connection.redactLockScreenNotifications) {
                DisplayedNotification(
                    notificationKey = notificationKey(wake),
                    title = connection.displayName,
                    body = fallbackBody,
                    isGenericFallback = false,
                    redactOnLockScreen = true,
                    publicLockScreenTitle = connection.displayName,
                    publicLockScreenBody = fallbackBody,
                    deepLinkUri = richDeepLink,
                )
            } else {
                DisplayedNotification(
                    notificationKey = notificationKey(wake),
                    title = summary.title,
                    body = summary.body,
                    isGenericFallback = false,
                    redactOnLockScreen = false,
                    publicLockScreenTitle = connection.displayName,
                    publicLockScreenBody = fallbackBody,
                    deepLinkUri = richDeepLink,
                )
            }
            postOrUpdateNotification(updated)
            updated
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Parses a raw zero-content `{ connId, seq }` map or JSON data message from FCM or domestic vendor push. */
    fun parseWakeEnvelope(dataMap: Map<String, String>): WakePayload? {
        val connId = dataMap["connId"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val seq = dataMap["seq"]?.trim()?.toLongOrNull() ?: return null
        return WakePayload(connId = connId, seq = seq)
    }

    private fun notificationKey(wake: WakePayload) = "${wake.connId}:${wake.seq}"
}

suspend fun fetchWakeNotification(transport: ApiTransport, seq: Long): WakeNotification? {
    if (seq < 0) return null
    val response = transport.send(TransportRequest(method = "GET", path = "/api/v1/notifications/$seq"))
    if (response.statusCode != 200) return null
    val notification = LumenBoxJson.default.decodeFromString(
        Notification.serializer(),
        response.body.toString(StandardCharsets.UTF_8),
    )
    if (notification.seq != seq || notification.itemId.isBlank()) return null
    return WakeNotification(
        seq = notification.seq,
        itemId = notification.itemId,
        kind = notification.kind,
        title = notification.title,
        body = notification.body,
        at = notification.at.isoInstant(),
        workId = notification.work?.id,
        workState = notification.work?.state,
    )
}
