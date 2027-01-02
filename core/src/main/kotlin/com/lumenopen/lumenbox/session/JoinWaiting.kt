package com.lumenopen.lumenbox.session

import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.storage.KeyStoreVault
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable

/** A sign-in that waits for an Admin to let its person in. It lets nobody in by itself: the server says so, when asked. */
@Serializable
data class JoinWait(
    val origin: String,
    val organisationName: String,
    /** The server's words for the person, when it sent any. */
    val message: String? = null,
    internal val token: String,
    /** How long to leave between two questions while the waiting page is open. */
    internal val seconds: Int,
) {
    override fun toString() = "JoinWait($origin)"
}

sealed interface JoinState {
    val organisationName: String

    /** @param unreached the server did not answer the last time it was asked; the wait goes on. */
    data class Waiting(val wait: JoinWait, val unreached: Boolean = false) : JoinState {
        override val organisationName get() = wait.organisationName
    }

    /**
     * The person was not let in by this wait: too long ago, or the server no longer knows it.
     *
     * @param declined an Admin turned the request down. A server from before client API 1.38 does not say so.
     */
    data class Over(override val organisationName: String, val origin: String, val declined: Boolean = false) : JoinState

    /** An Admin let the person in, and the account is on this phone. Which account is shown is the person's to say. */
    data class LetIn(override val organisationName: String, val connectionId: String) : JoinState
}

/**
 * The one wait of this phone (`docs/106 §8.1`, client API 1.37), kept in the vault so it outlives the app
 * being closed. Who is let in is the server's to say; this asks, and holds the answer for the pages.
 *
 * @param turn one question at a time on this phone, also from a screen with a coordinator of its own.
 * @param onPhone whether the account with this id is on this phone.
 * @param ask the server's answer: the account signed in to, or null while the request still waits, and where
 *   this phone has a newer sign-in of its own by now.
 */
class JoinWaiting internal constructor(
    private val vault: KeyStoreVault,
    private val turn: Mutex,
    private val onPhone: (connectionId: String) -> Boolean,
    private val ask: suspend (wait: JoinWait, idempotencyKey: String) -> JoinState.LetIn?,
) {
    private val _state = MutableStateFlow<JoinState?>(kept())
    val state: StateFlow<JoinState?> = _state.asStateFlow()

    /** The key a question went out with whose answer was not heard: the same question is answered the same. */
    private var unansweredKey: String? = null

    /** What became of the wait on another screen, one that was rebuilt since: its question may still have been out. */
    internal suspend fun catchUp() {
        if (_state.value !is JoinState.Waiting) return
        turn.withLock { takeKept() }
    }

    /** True when the wait shown here is still the one kept. */
    private fun takeKept(): Boolean {
        val shown = _state.value as? JoinState.Waiting ?: return false
        if (load() == shown.wait) return true
        _state.value = kept()
        return false
    }

    /** Asks again and again, for as long as the page that waits is in front. */
    suspend fun whileShown() {
        while (true) {
            check()
            delay(((_state.value as? JoinState.Waiting) ?: return).wait.seconds * 1_000L)
        }
    }

    /** Asks once. What is asked is finished even if the screen goes: the answer may be the sign-in. */
    suspend fun check() {
        if (_state.value !is JoinState.Waiting) return
        turn.withLock {
            // Answered, or given up, from another screen meanwhile.
            if (!takeKept()) return
            val wait = (_state.value as? JoinState.Waiting)?.wait ?: return
            withContext(NonCancellable) { question(wait) }
        }
    }

    private suspend fun question(wait: JoinWait) {
        val key = unansweredKey ?: UUID.randomUUID().toString().also { unansweredKey = it }
        val letIn = try {
            ask(wait, key)
        } catch (err: Exception) {
            // Only the server's own refusal ends a wait. No answer, one that is not LumenBox's, or a server in
            // trouble leaves it standing.
            if (err is ApiEnvelopeException && err.statusCode in 400..499 && err.statusCode != 429) {
                unansweredKey = null
                end(wait, JoinState.Over(wait.organisationName, wait.origin, declined = err.envelope.code == "join-declined"))
            } else {
                show(wait, JoinState.Waiting(wait, unreached = true))
            }
            return
        }
        unansweredKey = null
        if (letIn == null) return show(wait, JoinState.Waiting(wait))
        forget(wait)
        // Told also to a person who gave the wait up while it was asked: the account is here. Another wait begun
        // meanwhile goes on, and this account is only in the list.
        val now = _state.value
        if (now !is JoinState.Waiting || now.wait == wait) {
            // Kept until the person has said which account to show: this screen can be gone before they see it.
            val record = LetInRecord(letIn.organisationName, letIn.connectionId)
            runCatching {
                vault.write(LET_IN_NAMESPACE, KEY, LumenBoxJson.default.encodeToString(LetInRecord.serializer(), record).encodeToByteArray())
            }
            _state.value = letIn
        }
    }

    internal fun begin(wait: JoinWait) {
        vault.write(NAMESPACE, KEY, LumenBoxJson.default.encodeToString(JoinWait.serializer(), wait).encodeToByteArray())
        vault.deleteNamespace(LET_IN_NAMESPACE)
        unansweredKey = null
        _state.value = JoinState.Waiting(wait)
    }

    /** The person gives the wait up, or has read that it is over or that they are in. Their request stays with the Admins. */
    fun end() {
        (_state.value as? JoinState.Waiting)?.let { forget(it.wait) }
        vault.deleteNamespace(LET_IN_NAMESPACE)
        unansweredKey = null
        _state.value = null
    }

    /** Whatever the server at [origin] was asked before, this phone has a newer answer from it. */
    internal fun settled(origin: String) {
        load()?.takeIf { it.origin == origin }?.let(::forget)
        val now = _state.value
        if ((now as? JoinState.Waiting)?.wait?.origin == origin || (now as? JoinState.Over)?.origin == origin) _state.value = null
    }

    /** The server at [wait]'s address was asked to let somebody in again since: [wait] has nothing more to say. */
    internal fun askedAgainSince(wait: JoinWait): Boolean = load()?.let { it.origin == wait.origin && it != wait } == true

    private fun end(wait: JoinWait, next: JoinState) {
        forget(wait)
        show(wait, next)
    }

    /** Given up, or another one begun, meanwhile: nothing of [wait] comes back. */
    private fun show(wait: JoinWait, next: JoinState) {
        if ((_state.value as? JoinState.Waiting)?.wait == wait) _state.value = next
    }

    private fun forget(wait: JoinWait) {
        if (load() == wait) vault.deleteNamespace(NAMESPACE)
    }

    private fun load(): JoinWait? = read(NAMESPACE, JoinWait.serializer())

    private fun <T> read(namespace: String, serializer: KSerializer<T>): T? = runCatching {
        vault.read(namespace, KEY)?.takeIf { it.isNotEmpty() }
            ?.let { LumenBoxJson.default.decodeFromString(serializer, it.decodeToString()) }
    }.getOrNull()

    private fun kept(): JoinState? = load()?.let { JoinState.Waiting(it) }
        ?: read(LET_IN_NAMESPACE, LetInRecord.serializer())
            ?.takeIf { onPhone(it.connectionId) }?.let { JoinState.LetIn(it.organisationName, it.connectionId) }

    @Serializable
    private data class LetInRecord(val organisationName: String, val connectionId: String)

    private companion object {
        const val LET_IN_NAMESPACE = "join-let-in"
        const val NAMESPACE = "join-wait"
        const val KEY = "current"
    }
}
