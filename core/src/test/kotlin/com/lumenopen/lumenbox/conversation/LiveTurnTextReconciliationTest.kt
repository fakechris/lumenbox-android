package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.generated.models.Message
import com.lumenopen.lumenbox.generated.models.MessagePage
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * What the live bubble shows beside the record while a turn runs (`INV-2660`, `INV-2766`): the
 * words the server has not saved yet. The record is a checkpoint only when it is of this turn,
 * and a record this phone never saw the words of still counts — the stream replays nothing, so
 * what was missed while away is known only from what was saved.
 */
class LiveTurnTextReconciliationTest {
    private val json = LumenBoxJson.default

    private fun textFrame(delta: String): SseFrame =
        SseFrame(event = "text", data = """{"kind":"text","text":{"delta":${json.encodeToString(String.serializer(), delta)}}}""")

    private fun <T> ok(serializer: KSerializer<T>, value: T): TransportResponse =
        TransportResponse(200, mapOf("content-type" to "application/json"), json.encodeToString(serializer, value).toByteArray(StandardCharsets.UTF_8))

    /** A host whose saved messages are whatever the test says they are. */
    private class Host {
        private val json = LumenBoxJson.default
        val saved = mutableListOf<Message>()
        val store = InstallationStore(InMemoryKeyStoreVault(), File(Files.createTempDirectory("lumenbox-live-turn").toFile(), "store"))
        val transport = ApiTransport { req ->
            check(req.path.startsWith("/api/v1/conversations/c1/messages")) { "unexpected ${req.path}" }
            val body = json.encodeToString(MessagePage.serializer(), MessagePage(items = saved.toList()))
            TransportResponse(200, mapOf("content-type" to "application/json"), body.toByteArray(StandardCharsets.UTF_8))
        }

        /** Saves a record on the server at a moment of the server's clock: records are placed by these, as the cache sorts them. */
        fun save(id: String, seconds: Long, text: String): Message {
            val message = Message(
                id = id,
                conversationId = "c1",
                kind = "agent",
                at = OffsetDateTime.ofInstant(Instant.ofEpochSecond(1_764_279_000L + seconds), ZoneOffset.UTC),
                text = text,
            )
            saved += message
            return message
        }

        /** The same record on the server comes to hold more than it did. */
        fun grow(id: String, text: String) {
            val index = saved.indexOfFirst { it.id == id }
            check(index >= 0) { "no saved record $id" }
            saved[index] = saved[index].copy(text = text)
        }
    }

    private fun coordinator(host: Host): ConversationAndBoardCoordinator {
        host.store.addConnection(
            InstallationConnection(
                id = "live-turn",
                connId = "c_live",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "live-turn",
                serverOriginOrRelayUrl = "https://live.lumenbox.example",
            ),
        )
        return ConversationAndBoardCoordinator(
            connectionId = "live-turn",
            store = host.store,
            transportProvider = { host.transport },
        )
    }

    private fun liveText(coordinator: ConversationAndBoardCoordinator): String? =
        coordinator.liveTurns.value["c1"]?.responseText

    @Test
    fun `words missed while away are not shown twice once the catch-up saves them`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        assertEquals("A", liveText(coordinator))

        // Away while "B" is spoken: the catch-up finds "AB" saved. The stream replays nothing, so
        // "B" is known only from what was saved — and it is saved, so nothing of it is unsaved.
        val checkpoint = host.save("m1", 5, "AB")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "AB is saved under m1; nothing of it is unsaved")

        // "C" arrives live and is saved under the same message: only what is not saved is shown,
        // and then nothing once the record has it — the bubble never shows saved words again.
        coordinator.applyConversationStreamFrame("c1", textFrame("C"))
        assertEquals("C", liveText(coordinator), "only the word not yet saved")
        host.grow("m1", "ABC")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "ABC is saved; the record and the bubble do not both show C")
    }

    @Test
    fun `an earlier turn's record landing late does not cut this turn's words`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        // The draft begins on a record that stands before everything saved of this turn.
        host.save("m_base", 10, "earlier")
        coordinator.refreshConversationMessages("c1", requireConnection = true)

        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        assertEquals("A", liveText(coordinator))

        // The last turn's "A" was saved before the baseline record and reaches this phone only
        // now: not in the baseline, and its words match this turn's — but it is an earlier turn's.
        host.save("m0", 5, "A")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals(listOf("m0", "m_base"), coordinator.readCachedMessages("c1").map { it.id }, "the refresh brought it in, before the baseline")
        assertEquals("A", liveText(coordinator), "an earlier turn's words are not this turn's checkpoint")

        // This turn's own record stands after the baseline, and cuts as it should.
        host.save("m1", 20, "AB")
        coordinator.applyConversationStreamFrame("c1", textFrame("B"))
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "this turn's own record is its checkpoint")
    }

    @Test
    fun `a record that cannot be placed stops nothing`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        assertEquals("A", liveText(coordinator))

        // One record whose words match nothing this turn said — of this turn by its place, and
        // not placeable all the same — stands before this turn's real checkpoint.
        host.save("m_odd", 10, "unrelated")
        host.save("m1", 20, "AB")
        coordinator.applyConversationStreamFrame("c1", textFrame("B"))
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "the record after the unplaceable one is still this turn's checkpoint")

        // And once the odd one is passed, what is saved after it is trimmed too.
        coordinator.applyConversationStreamFrame("c1", textFrame("C"))
        assertEquals("C", liveText(coordinator))
    }

    @Test
    fun `a checkpoint half a second after the baseline is still of this turn`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        // The baseline lands on a whole second; the checkpoint half a second after it. Their times
        // are written with different fractional widths, and must still be told apart by the moment.
        host.save("m_base", 10, "earlier")
        coordinator.refreshConversationMessages("c1", requireConnection = true)

        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        host.save("m1", 10, "AB").let { m ->
            host.saved[host.saved.indexOf(m)] = m.copy(at = m.at!!.plusNanos(500_000_000L))
        }
        coordinator.applyConversationStreamFrame("c1", textFrame("B"))
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "half a second after the baseline is after the baseline")
    }

    @Test
    fun `an optimistic message still waiting for its ack does not set the baseline`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        host.save("m_base", 10, "earlier")
        coordinator.refreshConversationMessages("c1", requireConnection = true)

        // A person's message goes out and is cached at once, stamped by the phone's own clock —
        // which here runs ahead of the server's.
        val pending = CommittedMessage(
            id = "cmsg_pending",
            conversationId = "c1",
            clientMessageId = "cmsg_pending",
            role = com.lumenopen.lumenbox.contract.OpenEnum.Known(MessageRole.USER, MessageRole.USER.wireName),
            text = "go on",
            createdAt = OffsetDateTime.ofInstant(Instant.ofEpochSecond(1_764_279_000L + 9_000), ZoneOffset.UTC).toInstant().toString(),
            pendingSend = true,
            kind = "person",
        )
        host.store.openOfflineStore("live-turn").putJson(
            "conversationMessages",
            "c1",
            ListSerializer(CommittedMessage.serializer()),
            (coordinator.readCachedMessages("c1") + pending).sortedBy { it.createdAt },
        )

        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        // This turn's checkpoint, by the server's clock: far "before" the phone's stamp.
        host.save("m1", 20, "AB")
        coordinator.applyConversationStreamFrame("c1", textFrame("B"))
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "the phone's own stamp is not where the server's order begins")
    }

    @Test
    fun `two records each holding the same piece both count`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("AA"))
        assertEquals("AA", liveText(coordinator))

        // The turn said "A" twice, and each is its own record: both are saved, so nothing is unsaved.
        host.save("m1", 10, "A")
        host.save("m2", 20, "A")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "both A's are saved, one under each record")
    }

    @Test
    fun `a refresh that brings nothing new changes nothing`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("ABABX"))
        host.save("m1", 10, "A")
        host.save("m2", 20, "B")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("ABX", liveText(coordinator), "the first A and B are saved")

        // The same records, read again: no more is saved than a moment ago.
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("ABX", liveText(coordinator), "an unchanged record saves nothing more")
    }

    @Test
    fun `a record that grows after a catch-up is trimmed again`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("A"))

        // The catch-up finds more than this phone heard, and makes its words whole from the record.
        val checkpoint = host.save("m1", 10, "AB")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "AB is saved")

        // Read again before anything new arrives, and this time nothing is unsaved: the record is
        // all there is. It is still only saved up to here, and may grow.
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator))
        assertEquals("AB", checkpoint.text)

        // It grows while this phone is away again — "C" is saved before it reaches this phone.
        // A record taken as finished when it was read twice would be skipped for good.
        host.grow("m1", "ABC")
        coordinator.applyConversationStreamFrame("c1", textFrame("C"))
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "a record that grew after it was read unchanged still trims what it holds")

        // And the other way round: the word arrives live first, and is saved under it afterwards.
        coordinator.applyConversationStreamFrame("c1", textFrame("D"))
        assertEquals("D", liveText(coordinator))
        host.grow("m1", "ABCD")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "the grown record still trims what it now holds")
    }

    @Test
    fun `a new record that says more than the last one is its own piece, not that one grown`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("AAAX"))

        // Two records, each its own piece: "A", then "AA". Together they hold "AAA".
        host.save("m1", 10, "A")
        host.save("m2", 20, "AA")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("X", liveText(coordinator), "all of AAA is saved; the second record is not the first one grown")
    }

    @Test
    fun `a record that grows after another was saved replaces what it held, and is not added again`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("ABBBX"))

        host.save("m1", 10, "A")
        host.save("m2", 20, "B")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("BBX", liveText(coordinator), "A and the first B are saved")

        // The second record grows to "BB": saved is "A" + "BB" — not "A" + "B" + "BB".
        host.grow("m2", "BB")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("BX", liveText(coordinator), "what it held before is not counted a second time")
    }

    @Test
    fun `two records saved within one second are both taken, whichever way round the list has them`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("AB"))

        // One record on a whole second, the next half a second later. Their times are written with
        // different fractional widths, and the second still comes after the first.
        host.save("m1", 10, "A")
        host.save("m2", 10, "B").let { m ->
            host.saved[host.saved.indexOf(m)] = m.copy(at = m.at!!.plusNanos(500_000_000L))
        }
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals(listOf("m2", "m1"), coordinator.readCachedMessages("c1").map { it.id }, "the list has them by their written times")
        assertEquals("", liveText(coordinator), "A then B is what was saved, by the moment each was saved")
    }

    @Test
    fun `a record without a time that was there before the draft does not cut`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        // An earlier turn's record with no time of its own: there is nothing to place it by.
        host.save("m_old", 10, "A").let { m -> host.saved[host.saved.indexOf(m)] = m.copy(at = null) }
        coordinator.refreshConversationMessages("c1", requireConnection = true)

        // This turn begins with the same word.
        coordinator.applyConversationStreamFrame("c1", textFrame("A"))
        assertEquals("A", liveText(coordinator), "what was there before the draft began is not this turn's checkpoint")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("A", liveText(coordinator), "and does not become it by being read again")
    }

    @Test
    fun `a record of this turn without a time goes by its words alone, before the ones with a time`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("AB"))

        host.save("m_untimed", 10, "A").let { m -> host.saved[host.saved.indexOf(m)] = m.copy(at = null) }
        host.save("m2", 20, "B")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("", liveText(coordinator), "A and B are saved: the record without a time is taken as coming first")
    }

    @Test
    fun `a record longer than what this phone heard, but not starting with it, cuts nothing`() = runTest {
        val host = Host()
        val coordinator = coordinator(host)
        coordinator.applyConversationStreamFrame("c1", textFrame("AB"))

        // Longer than "AB", so not a prefix of it — and "AB" is not the start of it either: this is
        // not what was said with words missed after, and nothing of it is known to be saved.
        host.save("m_odd", 10, "unrelated")
        coordinator.refreshConversationMessages("c1", requireConnection = true)
        assertEquals("AB", liveText(coordinator), "nothing is guessed: the live words stay as they are")

        coordinator.applyConversationStreamFrame("c1", textFrame("C"))
        assertEquals("ABC", liveText(coordinator), "what this phone heard is still whole, and the next word lines up with it")
    }
}
