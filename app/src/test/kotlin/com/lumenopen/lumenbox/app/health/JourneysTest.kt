package com.lumenopen.lumenbox.app.health

import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.messageRoleFor
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class JourneysTest {
    private val build = HealthRecord("0.5.11", "123", 35, "standard")

    @Test fun wireContractAcrossChannels() {
        val keys = setOf("schema", "id", "platform", "version", "build", "osMajor", "channel", "event", "outcome", "duration", "code")
        for (channel in listOf("standard", "gms", "dev")) for (event in Event.entries) {
            val state = Journal().begin(build.copy(channel = channel), event, 10, true)
            if (channel == "dev" || channel == "standard" && event == Event.NOTIFICATION) {
                assertEquals(Journal(), state)
                continue
            }
            val start = state.queue.single()
            val id = UUID.fromString(start.id)
            assertEquals(4, id.version())
            assertEquals(2, id.variant())
            assertEquals(id.toString(), start.id)
            assertNotEquals(build.id, start.id)
            assertEquals("started", start.outcome)
            assertEquals("none", start.duration)
            assertEquals("none", start.code)
            assertEquals(channel, start.channel)
            assertEquals(event.name.lowercase(), start.event)
            for (result in End.entries) {
                val finished = state.finish(start.id, result, 1010)
                val terminal = finished.queue.last()
                assertEquals(start.id, terminal.id)
                assertEquals("1to5s", terminal.duration)
                assertEquals(result.outcome, terminal.outcome)
                assertEquals(if (result == End.SUCCESS) "none" else result.name.lowercase(), terminal.code)
                assertSame(finished, finished.finish(start.id, End.SUCCESS, 1011))
                for (row in finished.queue) {
                    assertEquals(keys, Json.parseToJsonElement(row.payload()).jsonObject.keys)
                    val request = journeyRequest(Destination("https://example.org", "fixture"), row)
                    assertEquals("POST", request.method)
                    assertEquals("https://example.org/v1/journeys", request.url.toString())
                    assertEquals("Bearer fixture", request.header("Authorization"))
                }
            }
        }
    }

    @Test fun unsafeRowsCannotBeUploaded() {
        val row = Journal().begin(build, Event.LOGIN, 0, true).queue.single()
        for (bad in listOf(
            row.copy(event = "notification"), row.copy(event = "unlisted"), row.copy(id = "business-id"),
            row.copy(version = "private"), row.copy(code = "auth"), row.copy(outcome = "success"),
            row.end(End.NETWORK, 1).copy(code = "raw"), row.end(End.SUCCESS, 1).copy(duration = "123"),
            row.end(End.ABANDONED, 100).copy(outcome = "failure"),
        )) assertThrows(IllegalArgumentException::class.java) { bad.payload() }
        assertEquals(End.TIMEOUT, SocketTimeoutException("secret").journeyEnd())
    }

    @Test fun bucketBoundaries() {
        assertEquals(
            listOf("lt1s", "lt1s", "1to5s", "1to5s", "5to30s", "5to30s", "30to120s", "30to120s", "ge120s"),
            listOf(0L, 999, 1000, 4999, 5000, 29999, 30000, 119999, 120000).map(::duration),
        )
    }

    @Test fun consentAndRetryIdentity() {
        val local = Journal().begin(build, Event.SHARE, 0, false)
        val localId = local.active.single().start.id
        assertTrue(local.finish(localId, End.SUCCESS, 10).queue.isEmpty())
        val first = Journal().begin(build, Event.LOGIN, 0, true)
        val restored = codec.decodeFromString<Journal>(codec.encodeToString(first))
        assertEquals(first.queue.single().payload(), restored.queue.single().payload())
        val id = restored.queue.single().id
        assertTrue(restored.localOnly().finish(id, End.SUCCESS, 101).queue.isEmpty())
        val retry = restored.finish(id, End.AUTH, 101).begin(build, Event.LOGIN, 102, true)
        assertNotEquals(id, retry.queue.last().id)
        assertEquals(listOf(id, id), retry.queue.take(2).map { it.id })
        assertSame(retry, retry.finish(id, End.SUCCESS, 103))
    }

    @Test fun offlineOverflowKeepsPairsAndActiveStarts() {
        var state = Journal().begin(build, Event.FIRST_REPLY, 0, true)
        val waiting = state.queue.single()
        repeat(100) {
            state = state.begin(build, Event.SHARE, 1, true)
            state = state.finish(state.queue.last().id, End.SUCCESS, 2)
        }
        state = state.finish(waiting.id, End.ABANDONED, 120000)
        assertEquals(64, state.queue.size)
        assertEquals(waiting, state.queue.first())
        assertTrue(state.queue.groupBy { it.id }.values.all { it.size == 2 })
    }

    @Test fun onlyCorrespondingFirstAnswerCounts() {
        fun row(id: String, kind: String) = CommittedMessage(
            id, "thread", role = messageRoleFor(kind), text = "private", kind = kind, createdAt = "",
        )
        val question = Question("thread", "receipt", "local")
        val person = row("group", "person").copy(sentIds = listOf("receipt"))
        val answer = row("answer", "agent")
        assertNull(question.result(listOf(answer), true))
        assertNull(question.result(listOf(person.copy(pendingSend = true), answer), true))
        assertNull(question.result(listOf(answer, person, row("state", "status"), answer.copy(text = "")), false))
        assertNull(question.result(listOf(person, answer.copy(conversationId = "other")), false))
        assertEquals(End.ABANDONED, question.result(listOf(person, row("next", "person"), answer), false))
        assertEquals(End.SUCCESS, question.result(listOf(person, answer), false))
        assertEquals(End.SUCCESS, question.result(listOf(person.copy(sentIds = emptyList(), clientMessageId = "local")), true))
    }
}
