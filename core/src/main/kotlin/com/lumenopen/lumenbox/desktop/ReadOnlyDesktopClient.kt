package com.lumenopen.lumenbox.desktop

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.AgentPage
import com.lumenopen.lumenbox.generated.models.DesktopClipboardRequest
import com.lumenopen.lumenbox.generated.models.DesktopClipboardResult
import com.lumenopen.lumenbox.generated.models.DesktopTicket
import com.lumenopen.lumenbox.generated.models.DesktopTicketRequest
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.RelayWebSocket
import com.lumenopen.lumenbox.relay.RelayWebSocketFactory
import com.lumenopen.lumenbox.relay.SocketRelayWebSocketFactory
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.builtins.ListSerializer
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable
data class AgentDesktopSummary(
    val id: String,
    val name: String,
    /** A short subtitle, e.g. "release manager" (`Agent.title`; `role` is a person's, not an agent's). */
    val title: String? = null,
    val status: String? = null,
    val hasDesktop: Boolean = true,
    /** The teams it is in (`Agent.teams`): what the roster's filter offers (INV-2760). */
    val teams: List<String> = emptyList(),
    @Transient val boxId: String? = null,
)

data class IssuedReadOnlyDesktopTicket(
    val agentId: String,
    val ticket: String,
    /** `DesktopTicket.path`: where to open the socket over HTTPS, the ticket already in it. */
    val streamPathWithTicket: String,
    /** `DesktopTicket.relayPath`: the same through the encrypted relay (a personal installation). */
    val relayPathWithTicket: String,
    val expiresInSeconds: Int,
)

enum class DesktopClipboardRefusal {
    Scope, DriveRole, Unavailable, NotFound, Unsupported, Failed;

    companion object {
        fun from(error: ApiEnvelopeException): DesktopClipboardRefusal = when (error.envelope.code) {
            "api-scope-needed" -> Scope
            "desktop-clipboard-refused" -> DriveRole
            "desktop-unavailable" -> Unavailable
            "api-not-found" -> NotFound
            "api-operation-unknown" -> Unsupported
            else -> Failed
        }
    }
}

/**
 * Why watching a desktop ended, or could not start (`INV-2764`): the kind the app turns into words
 * from resources. `DesktopWatchException.message` stays a short English log line.
 */
enum class DesktopWatchProblem {
    /** The person stopped watching. */
    STOPPED_BY_USER,

    /** The app went to the background and released the stream. */
    RELEASED_BACKGROUND,

    /** The person left the desktop page and the stream was released. */
    RELEASED_ON_PAGE_LEAVE,

    /** Starting to watch was cancelled before the stream was up. */
    WATCH_CANCELLED,

    /** The view ticket could not be asked for. */
    TICKET_REQUEST_FAILED,

    /** The ticketed stream could not be connected. */
    STREAM_CONNECT_FAILED,

    /** The stream's RFB bytes stopped decoding; watching stopped. */
    RFB_PROTOCOL_ERROR,

    /** The other end closed the stream. */
    STREAM_CLOSED_BY_PEER,

    /** The Mac's encrypted multiplexed channel is not connected, so no stream can open. */
    RELAY_MUX_OFFLINE,

    /** Offline, so the 60-second single-use view ticket cannot be asked for. */
    OFFLINE_TICKET_UNAVAILABLE,

    /** No binary stream opener is wired, so the stream channel cannot be opened. */
    STREAM_OPENER_MISSING,
}

/** A desktop watch could not start or was refused; `message` names the problem, for logs and tests. */
class DesktopWatchException(val problem: DesktopWatchProblem) : RuntimeException("desktop: ${problem.name}")

sealed interface DesktopViewerSessionState {
    data object Idle : DesktopViewerSessionState
    data class RequestingViewTicket(val agentId: String) : DesktopViewerSessionState
    data class ConnectingStream(val agentId: String, val path: String) : DesktopViewerSessionState
    data class WatchingReadOnly(
        val agentId: String,
        val snapshot: RfbFrameSnapshot,
    ) : DesktopViewerSessionState

    /** [reason] is the kind the app words; [detail] keeps the raw cause for logs and diagnostics. */
    data class Disconnected(
        val agentId: String,
        val reason: DesktopWatchProblem,
        val detail: String? = null,
    ) : DesktopViewerSessionState
}

/**
 * Binary byte-stream handle carrying strictly read-only RFB 3.8 traffic (`docs/110 §3.2, §4.4`).
 * Used identically over organisation direct WSS and the personal encrypted relay.
 */
interface DesktopByteStream : AutoCloseable {
    fun sendClientControlBytes(bytes: ByteArray)
    fun onServerBytes(listener: (ByteArray) -> Unit)
    fun onClosed(listener: (String) -> Unit)
    override fun close()
}

fun interface DesktopBinaryStreamOpener {
    suspend fun openReadOnlyStream(ticket: IssuedReadOnlyDesktopTicket): DesktopByteStream

    companion object {
        /** Opens a multiplexed `StreamTarget.VNC_RO` binary sub-stream inside the `Noise_IK` session. */
        fun overRelayMux(
            muxProvider: () -> RelayMux?,
            connectTimeoutMillis: Long = 8_000L,
        ): DesktopBinaryStreamOpener = DesktopBinaryStreamOpener { issued ->
            val mux = muxProvider()
                ?: throw DesktopWatchException(DesktopWatchProblem.RELAY_MUX_OFFLINE)
            val path = validatedTicketPath(issued.relayPathWithTicket, issued.ticket, relay = true)
            SocketRelayWebSocketFactory(startOnBinary = true)
                .connectThroughRelay(mux, path, connectTimeoutMillis).asDesktopStream()
        }

        /** Opens the ticketed direct WSS stream (`docs/106 §5 R6`). */
        fun overWebSocket(
            serverOriginProvider: () -> String,
            wsFactory: RelayWebSocketFactory = SocketRelayWebSocketFactory(startOnBinary = true),
            connectTimeoutMillis: Long = 8_000L,
        ): DesktopBinaryStreamOpener = DesktopBinaryStreamOpener { issued ->
            val targetUrl = resolveSecureWebSocketUrl(
                serverOrigin = serverOriginProvider(),
                streamPathWithTicket = validatedTicketPath(issued.streamPathWithTicket, issued.ticket, relay = false),
            )
            wsFactory.connect(targetUrl, connectTimeoutMillis).asDesktopStream()
        }

        private fun RelayWebSocket.asDesktopStream(): DesktopByteStream = object : DesktopByteStream {
            override fun sendClientControlBytes(bytes: ByteArray) {
                sendBinary(bytes)
            }

            override fun onServerBytes(listener: (ByteArray) -> Unit) {
                onBinary(listener)
            }

            override fun onClosed(listener: (String) -> Unit) {
                onClose { code, reason -> listener("WS $code $reason".trim()) }
            }

            override fun close() {
                close(1000, "Desktop viewer closed")
            }
        }

        private fun resolveSecureWebSocketUrl(
            serverOrigin: String,
            streamPathWithTicket: String,
        ): String {
            val originUri = URI.create(serverOrigin.trimEnd('/'))
            val wsScheme = when (originUri.scheme?.lowercase()) {
                "https", "wss" -> "wss"
                "http", "ws" -> {
                    val host = originUri.host?.lowercase().orEmpty()
                    if (host == "127.0.0.1" || host == "localhost" || host == "::1") "ws"
                    else throw RfbProtocolException("cleartext_ws_forbidden", "Refusing cleartext ws:// desktop stream off loopback")
                }
                else -> throw RfbProtocolException("invalid_origin", "Invalid desktop server origin")
            }
            val authority = originUri.rawAuthority
                ?: throw RfbProtocolException("invalid_origin", "Invalid server origin: $serverOrigin")
            return "$wsScheme://$authority$streamPathWithTicket"
        }

        private val relaySocketPath = Regex("/vnc-ro/[0-9]+/websockify")
        private val directSocketPath = Regex("/desktop/(?:b/[A-Za-z0-9_-]+/)?[0-9]+/websockify")

        internal fun validatedTicketPath(path: String, ticket: String, relay: Boolean): String {
            val route = path.substringBefore('?')
            val validRoute = relaySocketPath.matches(route) || (!relay && directSocketPath.matches(route))
            val expected = URLEncoder.encode(ticket, StandardCharsets.UTF_8.name())
            if (!validRoute || ticket.isBlank() || path != "$route?ticket=$expected") {
                throw RfbProtocolException("non_readonly_path_refused", "Invalid ticketed desktop WebSocket path")
            }
            return path
        }
    }
}

/**
 * Coordinates read-only Agent desktop watching (`docs/106 §5 R6`, `docs/110 §0.7, §4.4`, INV-2258):
 * - Requests single-use 60-second `view` tickets ONLY (`DesktopTicketRequest { mode: "view" }`).
 * - Verifies the ticketed direct and relay stream paths (rejecting any `/vnc/` control path).
 * - Streams RFB 3.8 frames through [ReadOnlyRfb38Decoder] with zero pointer/keyboard transmission.
 */
class ReadOnlyDesktopSessionCoordinator(
    private val connectionId: String,
    private val store: InstallationStore,
    private val transportProvider: () -> ApiTransport?,
    private val streamOpenerProvider: () -> DesktopBinaryStreamOpener?,
) {
    companion object {
        const val EXPECTED_MAX_TICKET_TTL_SECONDS = 60
        private const val AGENTS_CACHE_TABLE = "agentsDesktopSnapshot"
        private const val AGENTS_CACHE_ROW = "items"
        /** As many pages of agents as one read follows (50 on a page): an installation with more is not told apart here. */
        private const val MAX_AGENT_PAGES = 10
    }

    private class WatchStopped : CancellationException()

    private class Watch(val agentId: String) {
        lateinit var opening: Job
        var stream: DesktopByteStream? = null
        var decoder: ReadOnlyRfb38Decoder? = null

        fun close() {
            opening.cancel(WatchStopped())
            stream?.close()
        }
    }

    private val sessionLock = Any()
    private var activeWatch: Watch? = null

    private val _state = MutableStateFlow<DesktopViewerSessionState>(DesktopViewerSessionState.Idle)
    val state: StateFlow<DesktopViewerSessionState> = _state.asStateFlow()

    fun readCachedAgents(): List<AgentDesktopSummary> =
        runCatching {
            store.openOfflineStore(connectionId).getJson(
                AGENTS_CACHE_TABLE,
                AGENTS_CACHE_ROW,
                ListSerializer(AgentDesktopSummary.serializer()),
            )
        }.getOrNull().orEmpty()

    /**
     * Every agent of the installation, page by page (`INV-2760`): the roster can open the desktop
     * of an agent beyond the first page, and that agent must be among these. A page that cannot
     * be read fails the whole read, as the first page failing does — half a list is not taken for
     * the whole, and nothing is kept of it.
     */
    suspend fun refreshAgents(): List<AgentDesktopSummary> {
        val transport = transportProvider() ?: return readCachedAgents()
        val mapped = ArrayList<AgentDesktopSummary>()
        var cursor: String? = null
        var pages = 0
        while (true) {
            pages += 1
            val query = buildList {
                add("limit=50")
                if (!cursor.isNullOrBlank()) add("cursor=${URLEncoder.encode(cursor, StandardCharsets.UTF_8.name())}")
            }.joinToString("&")
            val res = transport.send(
                TransportRequest(
                    method = "GET",
                    path = "/api/v1/agents?$query",
                    headers = mapOf("Accept" to "application/json"),
                )
            )
            throwIfError(res.statusCode, res.body)

            val page = LumenBoxJson.default.decodeFromString(
                AgentPage.serializer(),
                String(res.body, StandardCharsets.UTF_8),
            )
            mapped += page.items.map { wire ->
                AgentDesktopSummary(
                    id = wire.id,
                    name = wire.name,
                    title = wire.title,
                    status = wire.status,
                    // Not said: watched for, and found out when a ticket is asked for.
                    hasDesktop = wire.hasDesktop ?: true,
                )
            }
            cursor = page.nextCursor?.takeIf { it.isNotBlank() } ?: break
            if (pages >= MAX_AGENT_PAGES) break
        }
        store.openOfflineStore(connectionId).putJson(
            AGENTS_CACHE_TABLE,
            AGENTS_CACHE_ROW,
            ListSerializer(AgentDesktopSummary.serializer()),
            mapped,
        )
        return mapped
    }

    /**
     * Requests a single-use 60-second `mode: "view"` ticket from `POST /api/v1/desktops/{agentId}/tickets`.
     * Refuses invalid ticketed socket paths or a TTL exceeding 60 seconds.
     */
    suspend fun issueReadOnlyTicket(agentId: String): IssuedReadOnlyDesktopTicket {
        require(agentId.isNotBlank()) { "agentId must not be blank" }
        val transport = transportProvider()
            ?: throw DesktopWatchException(DesktopWatchProblem.OFFLINE_TICKET_UNAVAILABLE)

        val reqBody = LumenBoxJson.default.encodeToString(
            DesktopTicketRequest.serializer(),
            DesktopTicketRequest(mode = "view"),
        ).toByteArray(StandardCharsets.UTF_8)

        val res = transport.send(
            TransportRequest(
                method = "POST",
                path = desktopPath(agentId, "tickets"),
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = reqBody,
                idempotencyKey = UUID.randomUUID().toString(),
            )
        )
        throwIfError(res.statusCode, res.body)

        val wire = LumenBoxJson.default.decodeFromString(
            DesktopTicket.serializer(),
            String(res.body, StandardCharsets.UTF_8),
        )
        require(wire.ticket.isNotBlank()) { "Server returned blank desktop view ticket" }
        require(wire.mode == "view") { "Server returned a '${wire.mode}' ticket; only view is asked for" }
        require(wire.expiresInSeconds in 1..EXPECTED_MAX_TICKET_TTL_SECONDS) {
            "Desktop view ticket TTL (${wire.expiresInSeconds}s) violates 60s single-use cap"
        }

        return IssuedReadOnlyDesktopTicket(
            agentId = agentId,
            ticket = wire.ticket,
            streamPathWithTicket = DesktopBinaryStreamOpener.validatedTicketPath(wire.path, wire.ticket, relay = false),
            relayPathWithTicket = DesktopBinaryStreamOpener.validatedTicketPath(wire.relayPath, wire.ticket, relay = true),
            expiresInSeconds = wire.expiresInSeconds,
        )
    }

    /**
     * Mints a fresh 60-second single-use `view` ticket and opens the read-only RFB 3.8 stream.
     * Automatically closes any previously open desktop stream first.
     */
    suspend fun startWatching(agentId: String): Unit = supervisorScope {
        val watch = Watch(agentId)
        val opening = async(start = CoroutineStart.LAZY) { openWatch(watch) }
        watch.opening = opening
        val previous = synchronized(sessionLock) {
            val old = activeWatch
            activeWatch = watch
            _state.value = DesktopViewerSessionState.RequestingViewTicket(agentId)
            old
        }
        previous?.close()
        try {
            opening.await()
        } catch (error: CancellationException) {
            if (error !is WatchStopped) {
                detachWatch(DesktopWatchProblem.WATCH_CANCELLED, expected = watch)?.close()
                throw error
            }
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend fun openWatch(watch: Watch) {
        val agentId = watch.agentId
        var fallback = DesktopWatchProblem.TICKET_REQUEST_FAILED
        try {
            val issued = issueReadOnlyTicket(agentId)
            synchronized(sessionLock) {
                if (activeWatch !== watch) return
                _state.value = DesktopViewerSessionState.ConnectingStream(agentId, issued.streamPathWithTicket.substringBefore('?'))
            }
            fallback = DesktopWatchProblem.STREAM_CONNECT_FAILED
            val opener = streamOpenerProvider()
                ?: throw DesktopWatchException(DesktopWatchProblem.STREAM_OPENER_MISSING)
            attachStream(watch, opener.openReadOnlyStream(issued))
        } catch (error: Throwable) {
            val reason = (error as? DesktopWatchException)?.problem ?: fallback
            detachWatch(reason, detail = error.message, expected = watch)?.stream?.close()
            throw error
        }
    }

    private fun attachStream(watch: Watch, byteStream: DesktopByteStream) {
        val decoder = ReadOnlyRfb38Decoder(
            sendToServer = { outbound ->
                // Guardrail: verify every outbound packet starts with an allowed read-only byte!
                assertAllowedReadOnlyClientPacket(outbound)
                byteStream.sendClientControlBytes(outbound)
            },
            onFrameUpdated = { snapshot ->
                synchronized(sessionLock) {
                    if (activeWatch === watch) {
                        _state.value = DesktopViewerSessionState.WatchingReadOnly(watch.agentId, snapshot)
                    }
                }
            },
        )

        val attached = synchronized(sessionLock) {
            if (activeWatch !== watch || !watch.opening.isActive) false
            else {
                watch.stream = byteStream
                watch.decoder = decoder
                true
            }
        }
        if (!attached) {
            byteStream.close()
            return
        }

        byteStream.onClosed { closeReason ->
            detachWatch(DesktopWatchProblem.STREAM_CLOSED_BY_PEER, detail = closeReason, expected = watch)
        }
        byteStream.onServerBytes { chunk ->
            if (!synchronized(sessionLock) { activeWatch === watch }) return@onServerBytes
            try {
                decoder.onServerBytes(chunk)
            } catch (err: Throwable) {
                detachWatch(DesktopWatchProblem.RFB_PROTOCOL_ERROR, detail = err.message, expected = watch)?.close()
            }
        }
    }

    fun requestFullRefresh() {
        val dec = synchronized(sessionLock) { activeWatch?.decoder }
        dec?.requestFullRefresh()
    }

    /** Cancels a pending upgrade or closes the live stream (e.g. on `Lifecycle.Event.ON_STOP`). */
    fun disconnect(reason: DesktopWatchProblem = DesktopWatchProblem.STOPPED_BY_USER) {
        detachWatch(reason)?.close()
    }

    private fun detachWatch(
        reason: DesktopWatchProblem,
        expected: Watch? = null,
        detail: String? = null,
    ): Watch? =
        synchronized(sessionLock) {
            val watch = activeWatch
            if (expected != null && watch !== expected) return@synchronized null
            activeWatch = null
            _state.value = if (watch == null) DesktopViewerSessionState.Idle
            else DesktopViewerSessionState.Disconnected(watch.agentId, reason, detail)
            watch
        }

    private fun assertAllowedReadOnlyClientPacket(packet: ByteArray) {
        if (packet.isEmpty()) return
        if (packet.contentEquals(ReadOnlyRfb38Decoder.RFB_3_8_VERSION_BANNER)) return
        if (packet.size == 1 && packet[0].toInt() == 1) return // SecurityType=None(1) or ClientInit(shared=1)
        val msgType = packet[0]
        check(
            msgType == ReadOnlyRfb38Decoder.CLIENT_MSG_SET_PIXEL_FORMAT ||
                msgType == ReadOnlyRfb38Decoder.CLIENT_MSG_SET_ENCODINGS ||
                msgType == ReadOnlyRfb38Decoder.CLIENT_MSG_FRAMEBUFFER_UPDATE_REQUEST
        ) {
            "Security violation: blocked non-read-only RFB client message type ${msgType.toInt() and 0xff}"
        }
    }

    suspend fun clipboard(agentId: String, request: DesktopClipboardRequest): DesktopClipboardResult {
        require(agentId.isNotBlank()) { "agentId must not be blank" }
        val transport = checkNotNull(transportProvider())
        val response = transport.send(
            TransportRequest(
                method = "POST",
                path = desktopPath(agentId, "clipboard"),
                headers = mapOf("Content-Type" to "application/json", "Accept" to "application/json"),
                body = LumenBoxJson.default.encodeToString(DesktopClipboardRequest.serializer(), request)
                    .toByteArray(StandardCharsets.UTF_8),
                idempotencyKey = UUID.randomUUID().toString(),
            )
        )
        throwIfError(response.statusCode, response.body)
        return LumenBoxJson.default.decodeFromString(
            DesktopClipboardResult.serializer(),
            String(response.body, StandardCharsets.UTF_8),
        )
    }

    private fun desktopPath(agentId: String, operation: String): String {
        val encodedAgent = URLEncoder.encode(agentId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        return "/api/v1/desktops/$encodedAgent/$operation"
    }

    private fun throwIfError(statusCode: Int, body: ByteArray) {
        if (statusCode in 200..299) return
        val env = runCatching {
            LumenBoxJson.default.decodeFromString(
                ApiErrorEnvelope.serializer(),
                String(body, StandardCharsets.UTF_8),
            )
        }.getOrNull()
        if (env != null) throw ApiEnvelopeException(statusCode, env)
        throw IllegalStateException("Desktop API failed with HTTP $statusCode")
    }
}
