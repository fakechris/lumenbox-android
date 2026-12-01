package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.auth.OrganisationTokenManager
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.ApiErrorEnvelope
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.relay.RelayMux
import com.lumenopen.lumenbox.relay.StreamTarget
import com.lumenopen.lumenbox.relay.VirtualStreamRequest
import com.lumenopen.lumenbox.storage.InstallationStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlin.coroutines.coroutineContext

data class SseFrame(
    val id: String? = null,
    val event: String = "message",
    val data: String,
    val retryMillis: Long? = null,
)

internal class SseHttpStatusException(val statusCode: Int) : RuntimeException("SSE stream failed with HTTP $statusCode")

/**
 * Stateful incremental Server-Sent Events (WHATWG SSE) line decoder (`docs/106 §4.2`, `docs/110 §2`).
 *
 * Handles arbitrary UTF-8 chunk splits across `\n`, `\r\n`, or `\r`, multi-line `data:` blocks,
 * `event:`, `id:` (`Last-Event-ID`), and comment keep-alives (`:`).
 */
class SseFrameParser(
    private val onFrame: (SseFrame) -> Unit,
) {
    private val lineBuffer = StringBuilder()
    private var pendingCarriageReturn = false

    private var currentId: String? = null
    private var currentEvent: String? = null
    private var currentRetry: Long? = null
    private val dataLines = mutableListOf<String>()

    fun feed(textChunk: String) {
        for (ch in textChunk) {
            if (pendingCarriageReturn) {
                pendingCarriageReturn = false
                if (ch == '\n') continue
            }
            when (ch) {
                '\r' -> {
                    pendingCarriageReturn = true
                    processLine(lineBuffer.toString())
                    lineBuffer.setLength(0)
                }
                '\n' -> {
                    processLine(lineBuffer.toString())
                    lineBuffer.setLength(0)
                }
                else -> lineBuffer.append(ch)
            }
        }
    }

    fun finish() {
        if (pendingCarriageReturn || lineBuffer.isNotEmpty()) {
            pendingCarriageReturn = false
            processLine(lineBuffer.toString())
            lineBuffer.setLength(0)
        }
        dispatchEventIfBuffered()
    }

    private fun processLine(line: String) {
        if (line.isEmpty()) {
            dispatchEventIfBuffered()
            return
        }
        if (line.startsWith(':')) {
            return // SSE comment / keep-alive
        }
        val colonIdx = line.indexOf(':')
        val field: String
        val rawVal: String
        if (colonIdx < 0) {
            field = line
            rawVal = ""
        } else {
            field = line.substring(0, colonIdx)
            val afterColon = line.substring(colonIdx + 1)
            rawVal = if (afterColon.startsWith(' ')) afterColon.substring(1) else afterColon
        }

        when (field) {
            "event" -> currentEvent = rawVal
            "data" -> dataLines.add(rawVal)
            "id" -> if (!rawVal.contains('\u0000')) {
                currentId = rawVal
            }
            "retry" -> rawVal.toLongOrNull()?.takeIf { it >= 0L }?.let { currentRetry = it }
        }
    }

    private fun dispatchEventIfBuffered() {
        if (dataLines.isEmpty()) {
            currentEvent = null
            currentRetry = null
            return
        }
        val joinedData = dataLines.joinToString("\n")
        val eventName = currentEvent?.takeIf { it.isNotEmpty() } ?: "message"
        val retry = currentRetry
        dataLines.clear()
        currentEvent = null
        currentRetry = null
        onFrame(
            SseFrame(
                id = currentId,
                event = eventName,
                data = joinedData,
                retryMillis = retry,
            )
        )
    }
}

/**
 * The device's access token for a stream's request, as every request of the session carries one
 * (`docs/110 §3.2.1`); `forceRefresh` once the Mac refused the one that was sent.
 */
fun interface RelayAccessToken {
    suspend fun accessToken(forceRefresh: Boolean): String?
}

/**
 * Dual-transport SSE stream connector (`docs/106 §4.2`, `docs/110 §2, §3.2`):
 * - Opens `GET /api/v1/events` (`StreamTarget.EVENTS`) or `GET /api/v1/conversations/{id}/stream`
 *   (`StreamTarget.CONVERSATION_STREAM`).
 * - Runs identically over `RelayMux.openStream(...)` in Personal Mac mode (with the device's bearer:
 *   the relay is a transport, not a credential, `docs/110 §3.2.1`) and authenticated
 *   `HttpURLConnection` streaming in Organisation HTTPS mode (enforcing `401 access-removed` wipe).
 */
fun interface LiveSseConnector {
    fun openSseStream(
        target: StreamTarget,
        path: String,
        lastEventId: String?,
    ): Flow<SseFrame>

    companion object {
        /** What refuses a request for want of a working access token. */
        private val deadAccessTokenCodes = setOf("api-credential-expired", "api-credential-invalid", "api-credential-needed")

        /**
         * Over the relay a stream is a socket to the server for one request (`src/web/phone-relay.ts`):
         * the Mac's frame answers it with its HTTP/1.1 answer, whose head is read off the stream before
         * the body. A refusal is answered as a request's is: the device removed ends the installation,
         * and a bearer that stopped working is refreshed once, the stream reopening from the same event.
         * A body without an answer head is a stream from an older host, and is read as it comes.
         *
         * @param authorization the device's access token; null leaves the stream without one.
         */
        fun overRelayMux(
            authorization: RelayAccessToken? = null,
            muxProvider: () -> RelayMux?,
        ): LiveSseConnector = LiveSseConnector { target, path, lastEventId ->
            flow {
                val mux = muxProvider() ?: throw IllegalStateException("Personal Mac relay session is not connected")
                var refreshed = false
                while (true) {
                    val token = authorization?.accessToken(refreshed)
                    val headers = LinkedHashMap<String, String>().apply {
                        put("Accept", "text/event-stream")
                        if (!lastEventId.isNullOrBlank()) put("Last-Event-ID", lastEventId)
                        if (token != null) put("Authorization", "Bearer $token")
                    }
                    // Credit for this stream is returned as the collector takes each chunk, not as it is
                    // parked here: a collector stopped in `emit` stops the Mac too (INV-2392).
                    val stream = mux.openStream(VirtualStreamRequest(target = target, path = path, headers = headers, manualWindow = true))
                    try {
                        val chunks = Channel<ByteArray>(Channel.UNLIMITED)
                        stream.onData { chunk, _ -> chunks.trySend(chunk) }
                        stream.onClose { chunks.close() }

                        val frames = ArrayDeque<SseFrame>()
                        val parser = SseFrameParser { frame -> frames.addLast(frame) }
                        // One decoder for the whole body: a record can end inside a multi-byte character
                        // (the sender slices at its credit, or at the record cap), and a character split
                        // across two records is one character, not two replacement ones.
                        val utf8 = RelayBodyDecoder()
                        suspend fun feed(piece: ByteArray, acknowledge: Boolean) {
                            parser.feed(utf8.decode(piece))
                            while (frames.isNotEmpty()) emit(frames.removeFirst())
                            if (acknowledge) stream.acknowledgeRead(piece.size)
                        }

                        val answer = RelayStreamAnswer()
                        while (!answer.decided) {
                            // The stream ended before saying what it is: what came is read as the body.
                            val piece = chunks.receiveCatching().getOrNull() ?: break
                            answer.absorb(piece)
                            stream.acknowledgeRead(piece.size)
                        }
                        if (answer.isHttp && answer.status !in 200..299) {
                            // The rest of the stream is the refusal's body: small and soon ended, or the
                            // stream is given up rather than waited on.
                            if (answer.afterHead.size > REFUSAL_BODY_LIMIT_BYTES) {
                                throw IllegalStateException("SSE stream refusal body exceeds $REFUSAL_BODY_LIMIT_BYTES bytes")
                            }
                            val body = answer.afterHead + chunks.drain(
                                limitBytes = REFUSAL_BODY_LIMIT_BYTES - answer.afterHead.size,
                                timeoutMillis = REFUSAL_TIMEOUT_MILLIS,
                                consumed = { piece -> stream.acknowledgeRead(piece.size) },
                            )
                            val envelope = ApiErrorEnvelope.inBody(body)
                            if (envelope != null && envelope.isAccessRemoved) throw ApiEnvelopeException(answer.status, envelope)
                            if (authorization != null && !refreshed && envelope != null && envelope.code in deadAccessTokenCodes) {
                                refreshed = true
                                continue
                            }
                            val code = envelope?.let { " (${it.code})" } ?: ""
                            throw IllegalStateException("SSE stream refused with HTTP ${answer.status}$code")
                        }
                        // What came after the head was credited with the pieces it arrived in.
                        if (answer.afterHead.isNotEmpty()) feed(answer.afterHead, acknowledge = false)
                        for (chunk in chunks) feed(chunk, acknowledge = true)
                        // The stream's end: what the decoder still holds, if the stream cut a character.
                        parser.feed(utf8.end())
                        parser.finish()
                        while (frames.isNotEmpty()) emit(frames.removeFirst())
                        return@flow
                    } finally {
                        runCatching { stream.close() }
                    }
                }
            }
        }

        fun overOrganisationHttps(
            connectionId: String,
            store: InstallationStore,
            tokenManager: OrganisationTokenManager,
        ): LiveSseConnector = LiveSseConnector { _, path, lastEventId ->
            flow {
                val connection = store.findById(connectionId)
                    ?: throw IllegalStateException("Organisation connection $connectionId missing")
                val baseOrigin = connection.serverOriginOrRelayUrl.trimEnd('/')
                var token = tokenManager.validAccessToken(connectionId, forceRefresh = false)
                var conn = openHttpsStreamConnection(baseOrigin, path, token, lastEventId)
                if (conn.responseCode == 401) {
                    val errBody = conn.errorStream?.use { it.readBytes() } ?: ByteArray(0)
                    conn.disconnect()
                    checkAccessRemovedOrNull(errBody)?.let { env ->
                        tokenManager.clearMemoryToken(connectionId)
                        store.wipeConnection(connectionId)
                        throw ApiEnvelopeException(401, env)
                    }
                    token = tokenManager.validAccessToken(connectionId, forceRefresh = true)
                    conn = openHttpsStreamConnection(baseOrigin, path, token, lastEventId)
                }
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val errBytes = conn.errorStream?.use { it.readBytes() } ?: ByteArray(0)
                        checkAccessRemovedOrNull(errBytes)?.let { env ->
                            if (code == 401) {
                                tokenManager.clearMemoryToken(connectionId)
                                store.wipeConnection(connectionId)
                            }
                            throw ApiEnvelopeException(code, env)
                        }
                        throw SseHttpStatusException(code)
                    }
                    val buffered = ArrayDeque<SseFrame>()
                    val parser = SseFrameParser { frame -> buffered.addLast(frame) }
                    BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        val charBuf = CharArray(2048)
                        while (coroutineContext.isActive) {
                            val read = reader.read(charBuf)
                            if (read < 0) break
                            parser.feed(String(charBuf, 0, read))
                            while (buffered.isNotEmpty()) {
                                emit(buffered.removeFirst())
                            }
                        }
                        parser.finish()
                        while (buffered.isNotEmpty()) {
                            emit(buffered.removeFirst())
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }.flowOn(Dispatchers.IO)
        }

        private fun openHttpsStreamConnection(
            baseOrigin: String,
            path: String,
            bearerToken: String,
            lastEventId: String?,
        ): HttpURLConnection =
            (URI.create("$baseOrigin$path").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 90_000
                useCaches = false
                instanceFollowRedirects = false
                setRequestProperty("Accept", "text/event-stream")
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Authorization", "Bearer $bearerToken")
                if (!lastEventId.isNullOrBlank()) {
                    setRequestProperty("Last-Event-ID", lastEventId)
                }
            }

        private fun checkAccessRemovedOrNull(body: ByteArray): ApiErrorEnvelope? {
            if (body.isEmpty()) return null
            return runCatching {
                LumenBoxJson.default.decodeFromString(
                    ApiErrorEnvelope.serializer(),
                    String(body, StandardCharsets.UTF_8),
                )
            }.getOrNull()?.takeIf { it.isAccessRemoved }
        }
    }
}

/** What a relay stream begins with: the server's HTTP/1.1 answer (`src/web/phone-relay.ts`), head first, or a bare body from an older host. */
private class RelayStreamAnswer {
    private val received = java.io.ByteArrayOutputStream()

    /** Whether what came is known to be an answer's head or a bare body. */
    var decided = false
        private set
    var isHttp = false
        private set
    var status = 0
        private set

    /** What came after the head, or everything when the body is bare. */
    val afterHead: ByteArray
        get() = received.toByteArray()

    fun absorb(chunk: ByteArray) {
        received.write(chunk)
        if (decided) return
        val all = received.toByteArray()
        val text = String(all, StandardCharsets.ISO_8859_1)
        when {
            "HTTP/1.1 ".startsWith(text) || "HTTP/1.0 ".startsWith(text) -> return // too little to tell by yet
            text.startsWith("HTTP/1.1 ") || text.startsWith("HTTP/1.0 ") -> {
                isHttp = true
                val end = text.indexOf("\r\n\r\n")
                if (end < 0) {
                    // A head that does not end is not an answer: the stream is given up, not waited on.
                    if (all.size > HEAD_LIMIT_BYTES) throw IllegalStateException("Relay stream answer head exceeds $HEAD_LIMIT_BYTES bytes")
                    return
                }
                decided = true
                status = text.substring(0, end).substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                received.reset()
                received.write(all, end + 4, all.size - end - 4)
            }
            else -> decided = true
        }
    }
}

private const val REFUSAL_BODY_LIMIT_BYTES = 64 * 1024
private const val REFUSAL_TIMEOUT_MILLIS = 5_000L

/** The most an answer's head can be: the server's own headers are a few hundred bytes. */
private const val HEAD_LIMIT_BYTES = 16 * 1024

/**
 * UTF-8 across the records of one relay stream, holding the bytes of a character that a record cut
 * for the next one. A decoder leaves an incomplete character unconsumed in its input, as the direct
 * HTTPS reader's `InputStreamReader` keeps it in its own buffer; those bytes are kept here and put
 * before the next record. Malformed bytes become replacement characters, as they do there.
 */
private class RelayBodyDecoder {
    private val decoder: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    private val out = CharBuffer.allocate(4096)
    /** The bytes of a character a record cut, to go before the next record. */
    private var pending = ByteArray(0)

    /** The record's text, less the bytes of a character it cut, which the next record completes. */
    fun decode(piece: ByteArray): String {
        val bytes = if (pending.isEmpty()) piece else pending + piece
        pending = ByteArray(0)
        val text = StringBuilder()
        val input = ByteBuffer.wrap(bytes)
        // Not the end of the input: a character the record cuts is left for the next one.
        while (true) {
            val result = decoder.decode(input, out, false)
            drain(text)
            if (result.isUnderflow) break
        }
        if (input.hasRemaining()) {
            pending = bytes.copyOfRange(input.position(), bytes.size)
        }
        return text.toString()
    }

    /** The stream's end: what is still held, a whole character or a replacement one.
     */
    fun end(): String {
        val text = StringBuilder()
        val input = ByteBuffer.wrap(pending)
        pending = ByteArray(0)
        while (true) {
            val result = decoder.decode(input, out, true)
            drain(text)
            if (result.isUnderflow) break
        }
        while (true) {
            val result = decoder.flush(out)
            drain(text)
            if (result.isUnderflow) break
        }
        return text.toString()
    }

    private fun drain(text: StringBuilder) {
        // Through `Buffer`: the `CharBuffer` overrides of these are newer than the oldest Android
        // this app runs on, and the check for such calls (INV-2293) refuses them.
        (out as Buffer).flip()
        text.append(out)
        (out as Buffer).clear()
    }
}

/**
 * Everything a closed channel still holds, as one array; no more than `limitBytes` in all, and ended
 * within `timeoutMillis`. Each piece is handed to `consumed` once taken, so its credit can go back
 * while more is still to come: a refusal's body can be longer than the window.
 */
private suspend fun ReceiveChannel<ByteArray>.drain(limitBytes: Int, timeoutMillis: Long, consumed: (ByteArray) -> Unit): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val channel = this
    val read = withTimeoutOrNull(timeoutMillis) {
        for (piece in channel) {
            if (out.size() + piece.size > limitBytes) throw IllegalStateException("SSE stream refusal body exceeds $limitBytes bytes")
            out.write(piece)
            consumed(piece)
        }
    }
    if (read == null) throw IllegalStateException("SSE stream refusal did not end within $timeoutMillis ms")
    return out.toByteArray()
}
