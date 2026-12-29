package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.auth.AuthProblem
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.security.MessageDigest

class AttachmentImagesTest {
    @Test
    fun `message metadata wins over legacy names and survives the offline store`() {
        val message = message(
            ""","files":["same.txt","same.txt"],"attachments":[
                {"id":"one","name":"same.txt","mimeType":"image/png","sizeBytes":90},
                {"id":"two","name":"same.txt","mimeType":"image/png","deliverableId":"dl_explicit",
                 "unavailable":true,"unavailableReason":"not-kept"}
            ]""",
        )
        val cached = LumenBoxJson.default.encodeToString(CommittedMessage.serializer(), message)
        val (first, second) = LumenBoxJson.default.decodeFromString(CommittedMessage.serializer(), cached).attachments
        assertEquals("one", first.attachmentId)
        assertEquals("same.txt", first.name)
        assertEquals("image/png", first.mimeType)
        assertEquals("image", first.kind)
        assertEquals(90L, first.sizeBytes)
        assertNull(first.deliverableId)
        assertEquals("two", second.attachmentId)
        assertTrue(second.unavailable)
        assertEquals("not-kept", second.unavailableReason)
        assertEquals("dl_explicit", second.deliverableId)
    }

    @Test
    fun `names alone never authorize a download or deliverable lookup`() = runTest {
        val files = message(""","files":["same.png","same.png"]""").attachments
        assertEquals(2, files.map { it.id }.distinct().size)
        files.forEach {
            assertNull(it.attachmentId)
            assertNull(it.deliverableId)
            assertEquals("application/octet-stream", it.mimeType)
            assertEquals(AttachmentImage.Missing, fetchAttachmentImage({ error("No network") }, "conv", it))
        }
        val withoutSnapshot = image("kept").copy(unavailable = true, deliverableId = "dl_explicit")
        assertEquals(AttachmentImage.Missing, fetchAttachmentImage({ error("No network") }, "conv", withoutSnapshot))
    }

    @Test
    fun `same name images use distinct ids and verify the snapshot bytes`() = runTest {
        val first = byteArrayOf(1, 2, 3)
        val second = byteArrayOf(3, 2, 1)
        val images = mapOf("one" to first, "two" to second)
        val calls = mutableListOf<String>()
        val transport = ApiTransport { request ->
            calls += request.path
            val id = request.path.split('/')[4]
            val bytes = images.getValue(id)
            if (request.path == base(id)) ticket(id, bytes) else TransportResponse(200, body = bytes)
        }

        for ((id, expected) in images) {
            val result = fetchAttachmentImage({ transport }, "conv", image(id)) as AttachmentImage.Available
            assertArrayEquals(expected, result.bytes)
        }
        assertEquals(listOf(base("one"), content("one"), base("two"), content("two")), calls)
        val mismatched = ApiTransport { request ->
            if (request.path == base("one")) ticket("one", first) else TransportResponse(200, body = second)
        }
        assertEquals(AttachmentImage.Unavailable, fetchAttachmentImage({ mismatched }, "conv", image("one")))
    }

    @Test
    fun `content link must stay on this installation and name this attachment`() = runTest {
        for (url in listOf(
            "https://other.example${content("one")}", "//other.example${content("one")}",
            content("two"), "${base("one")}/../two/content?link=fixture",
            "${content("one")}&next=https://other.example",
        )) {
            val transport = ApiTransport { request ->
                assertEquals(base("one"), request.path)
                ticket("one", byteArrayOf(1), url)
            }
            assertEquals(AttachmentImage.Unavailable, fetchAttachmentImage({ transport }, "conv", image("one")))
        }
    }

    @Test
    fun `only a missing snapshot permits the explicit deliverable fallback`() = runTest {
        for ((status, code, expected) in listOf(
            Triple(401, "access-removed", AttachmentImage.Denied),
            Triple(401, "api-credential-expired", AttachmentImage.SignInRequired),
            Triple(401, "", AttachmentImage.SignInRequired),
            Triple(403, "api-scope-needed", AttachmentImage.Denied),
            Triple(404, "api-not-found", AttachmentImage.Denied),
            Triple(410, "link-expired", AttachmentImage.Denied),
            Triple(404, "attachment-missing", AttachmentImage.Missing),
            Triple(503, "api-internal", AttachmentImage.Retryable),
        )) {
            for (afterTicket in listOf(false, true)) {
                val transport = ApiTransport { request ->
                    if (afterTicket && request.path == base("one")) ticket("one", byteArrayOf(1))
                    else TransportResponse(status, body = """{"code":"$code","error":"Fixture","requestId":"fixture"}""".toByteArray())
                }
                val attachment = image("one").copy(deliverableId = "dl_explicit")
                assertEquals(expected, fetchAttachmentImage({ transport }, "conv", attachment))
            }
        }
    }

    @Test
    fun `network failure can retry but a refused refresh needs sign in`() = runTest {
        val offline = ApiTransport { throw IOException("offline") }
        val expired = ApiTransport { throw OrganisationAuthException(AuthProblem.REFRESH_DENIED_HTTP) }
        assertEquals(AttachmentImage.Retryable, fetchAttachmentImage({ offline }, "conv", image("one")))
        assertEquals(AttachmentImage.SignInRequired, fetchAttachmentImage({ expired }, "conv", image("one")))
    }

    @Test
    fun `cached digest still requires authorized matching metadata`() = runTest {
        val bytes = byteArrayOf(1)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        for ((metadata, expected) in listOf(
            ticket("one", bytes) to AttachmentImage.Revalidated,
            TransportResponse(401) to AttachmentImage.SignInRequired,
            TransportResponse(403) to AttachmentImage.Denied,
            TransportResponse(404, body = """{"code":"attachment-missing","error":"Fixture","requestId":"fixture"}""".toByteArray()) to AttachmentImage.Missing,
        )) {
            var requests = 0
            val transport = ApiTransport {
                assertEquals(base("one"), it.path)
                requests++
                metadata
            }
            assertEquals(expected, fetchAttachmentImage({ transport }, "conv", image("one"), digest))
            assertEquals(1, requests)
        }
    }

    @Test
    fun `Tell Markdown from history uses a conversation attachment and checks the retained copy`(
        @org.junit.jupiter.api.io.TempDir directory: java.io.File,
    ) = runTest {
        val file = message(""","attachments":[{"id":"at_file","name":"对比研究.md","mimeType":"text/plain; charset=utf-8"}]""")
            .attachments.single()
        val source = "# 对比研究\r\n"
        val original = source.encodeToByteArray()
        var bytes = original
        var url = content("at_file")
        var downloads = 0
        val transport = ApiTransport { request ->
            if (request.path == base("at_file")) {
                val metadata = ticket("at_file", original, url).body.decodeToString()
                    .replace("same.png", file.name).replace("image/png", file.mimeType)
                TransportResponse(200, body = metadata.encodeToByteArray())
            } else {
                assertEquals(content("at_file"), request.path)
                downloads++
                TransportResponse(200, body = bytes)
            }
        }
        val coordinator = ConversationAndBoardCoordinator("conn", InstallationStore(InMemoryKeyStoreVault(), directory), { transport })
        val preview = coordinator.resolveAttachmentPreview("conv", file)
        assertEquals(source, coordinator.readMarkdownPreview(preview))
        assertEquals(file, preview.sourceAttachment)
        suspend fun rejected(read: suspend () -> Unit) {
            assertTrue(runCatching { read() }.exceptionOrNull() is ConversationBoardException)
        }
        rejected { coordinator.resolveAttachmentPreview("other", file) }
        rejected { coordinator.resolveAttachmentPreview("conv", file.copy(unavailable = true)) }
        url = "https://example.org/" + content("at_file")
        rejected { coordinator.resolveAttachmentPreview("conv", file) }
        assertEquals(1, downloads)
        bytes = ByteArray(original.size)
        rejected { coordinator.readMarkdownPreview(preview) }
        bytes = original.copyOf(1)
        rejected { coordinator.downloadDeliverable(preview) }
    }

    private fun message(fields: String): CommittedMessage =
        LumenBoxJson.default.decodeFromString(Message.serializer(), """{"id":"m","conversationId":"conv","kind":"agent"$fields}""").toDomain()

    private fun image(id: String) = AttachmentSummary(id, "same.png", "image/png", attachmentId = id)

    private fun base(id: String) = "/api/v1/attachments/$id"

    private fun content(id: String) = "${base(id)}/content?link=fixture"

    private fun ticket(id: String, bytes: ByteArray, url: String = content(id)): TransportResponse {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return TransportResponse(
            200,
            body = """{"id":"$id","conversationId":"conv","name":"same.png","mimeType":"image/png",
                "sizeBytes":${bytes.size},"sha256":"$sha","url":"$url","urlExpiresAt":"2030-01-01T00:00:00Z"}""".toByteArray(),
        )
    }
}
