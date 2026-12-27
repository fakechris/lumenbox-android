package com.lumenopen.lumenbox.app.health

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.CommittedMessage
import com.lumenopen.lumenbox.conversation.MessageRole
import com.lumenopen.lumenbox.conversation.PendingMessageDelivery

/** Receipt references stay in this pane, never in the diagnostic journal. */
internal data class Question(val conversation: String, val id: String, val clientId: String?) {
    fun result(messages: List<CommittedMessage>, streaming: Boolean): End? {
        val rows = messages.filter { it.conversationId == conversation }
        val index = rows.indexOfFirst {
            it.id == id || id in it.sentIds || clientId != null && it.clientMessageId == clientId
        }
        if (index < 0) return null
        val question = rows[index]
        if (question.pendingDelivery is PendingMessageDelivery.Failed) return End.UNAVAILABLE
        if (question.pendingSend) return null
        for (row in rows.drop(index + 1)) {
            when ((row.role as? OpenEnum.Known)?.value) {
                MessageRole.USER -> return End.ABANDONED
                MessageRole.ASSISTANT -> if (row.kind in setOf(null, "agent", "question") &&
                    (row.text.isNotBlank() || !row.question.isNullOrBlank() || row.attachments.isNotEmpty() || row.cards.isNotEmpty())
                ) return End.SUCCESS
                else -> Unit
            }
        }
        // An uncommitted stream carries no receipt. Only use it for an unambiguous first turn.
        return if (streaming && index == 0) End.SUCCESS else null
    }
}

internal class FirstReply {
    private var attempt: Attempt? = null
    var question by mutableStateOf<Question?>(null)
        private set

    fun begin(next: Attempt?) {
        finish(End.ABANDONED)
        attempt = next
    }

    fun sent(message: CommittedMessage) {
        if (attempt != null) question = Question(message.conversationId, message.id, message.clientMessageId)
    }

    fun finish(end: End) {
        attempt?.finish(end)
        attempt = null
        question = null
    }
}
