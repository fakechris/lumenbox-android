package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/**
 * The refusals of the conversation and board coordinator carry a typed reason (`INV-2764`): the
 * words a person reads live in the app; here the kind and its argument are what is asserted.
 */
class ConversationBoardProblemsTest {

    private fun newTestStore(tmpDir: File): InstallationStore {
        val vault = InMemoryKeyStoreVault()
        val store = InstallationStore(vault, File(tmpDir, "store"))
        store.addConnection(
            InstallationConnection(
                id = "conn_alpha",
                connId = "c_alpha",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Alpha Org",
                serverOriginOrRelayUrl = "https://alpha.lumenbox.example",
            )
        )
        return store
    }

    @Test
    fun `offline stop, preview and download carry their offline reasons`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2764-board-offline").toFile()
        try {
            val store = newTestStore(tmpDir)
            val coordinator = ConversationAndBoardCoordinator("conn_alpha", store, { null })

            val stopError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.stopConversationTurn("conv_1") }
            }
            assertEquals(ConversationBoardProblem.STOP_NOT_SENT_OFFLINE, stopError.reason)

            val previewError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.resolveDeliverablePreview("dlv_1") }
            }
            assertEquals(ConversationBoardProblem.PREVIEW_LINK_OFFLINE, previewError.reason)

            val ticket = DeliverablePreviewTicket(
                id = "dlv_1",
                title = "audit-summary.md",
                mimeType = "text/markdown",
                url = "https://alpha.lumenbox.example/api/v1/deliverables/dlv_1/content?link=tok",
                expiresAt = "2026-12-06T21:00:00Z",
            )
            val downloadError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.downloadDeliverable(ticket) }
            }
            assertEquals(ConversationBoardProblem.DELIVERABLE_DOWNLOAD_OFFLINE, downloadError.reason)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a gone deliverable, an expired link and an empty message carry their reasons`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2764-board-gone").toFile()
        try {
            val store = newTestStore(tmpDir)
            val transport = ApiTransport { req ->
                when {
                    req.path.startsWith("/api/v1/deliverables/dlv_gone") ->
                        TransportResponse(
                            404,
                            emptyMap(),
                            """{"code":"api-not-found","error":"no such thing","requestId":"r"}"""
                                .toByteArray(StandardCharsets.UTF_8),
                        )
                    req.path.contains("/api/v1/deliverables/dlv_old/content") ->
                        TransportResponse(410, emptyMap(), ByteArray(0))
                    else -> TransportResponse(404, emptyMap(), ByteArray(0))
                }
            }
            val coordinator = ConversationAndBoardCoordinator("conn_alpha", store, { transport })

            val goneError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.resolveDeliverablePreview("dlv_gone") }
            }
            assertEquals(ConversationBoardProblem.DELIVERABLE_MISSING, goneError.reason)

            val expiredTicket = DeliverablePreviewTicket(
                id = "dlv_old",
                title = "audit-summary.md",
                mimeType = "text/markdown",
                url = "https://alpha.lumenbox.example/api/v1/deliverables/dlv_old/content?link=tok",
                expiresAt = "2026-12-06T21:00:00Z",
            )
            val expiredError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking { coordinator.downloadDeliverable(expiredTicket) }
            }
            assertEquals(ConversationBoardProblem.DELIVERABLE_LINK_EXPIRED, expiredError.reason)

            val missingContent = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.downloadDeliverable(expiredTicket.copy(url = "/api/v1/deliverables/dlv_deleted/content?link=tok"))
                }
            }
            assertEquals(ConversationBoardProblem.DELIVERABLE_MISSING, missingContent.reason)

            val emptyError = assertThrows(ConversationBoardException::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.sendMessageWithAttachments(conversationId = "conv_1", text = "   ")
                }
            }
            assertEquals(ConversationBoardProblem.MESSAGE_EMPTY, emptyError.reason)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `a server without conversation creation refuses with its reason`() = runTest {
        val tmpDir = Files.createTempDirectory("lumenbox-inv2764-create-unsupported").toFile()
        try {
            val store = newTestStore(tmpDir)
            val transport = ApiTransport { req ->
                when (req.path) {
                    "/api/v1/meta" -> TransportResponse(
                        200,
                        emptyMap(),
                        """
                        {"api":"1.7","server":"0.4","installation":{"mode":"organisation"},
                         "capabilities":[],"preview":[]}
                        """.trimIndent().toByteArray(StandardCharsets.UTF_8),
                    )
                    else -> TransportResponse(404, emptyMap(), ByteArray(0))
                }
            }
            val coordinator = LightManagementCoordinator("conn_alpha", store, { transport })
            coordinator.refreshConversationCreationSupport()

            val error = assertThrows(ConversationCreationUnavailable::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.createConversation(primaryAgentId = "coder")
                }
            }
            assertEquals(LightManagementProblem.CONVERSATION_CREATION_UNSUPPORTED, error.reason)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
