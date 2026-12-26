package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.app.health.Attempt
import com.lumenopen.lumenbox.app.health.End
import com.lumenopen.lumenbox.app.health.Event
import com.lumenopen.lumenbox.app.health.journeyEnd
import com.lumenopen.lumenbox.app.health.startJourney
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.share.ShareSendException
import com.lumenopen.lumenbox.share.ShareSendProblem
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one send of a share (`INV-2276`), kept by the activity the sheet is in — not by the sheet,
 * which does not outlive its being made again. A sheet made again under its send — the phone
 * turned — finds that send going, starts none a second time, and is there to show what came of it.
 *
 * The send itself is [send]'s, and runs to its end though every sheet goes away under it: what was
 * pressed for is not left half in the outbox. What comes of it is held in [state] until a sheet is
 * up to show it in; with none, it is said out loud.
 */
internal class ShareSendAttempt(application: Application) : AndroidViewModel(application) {
    private var journey: Attempt? = null

    fun importing() {
        if (state == State.Idle && journey == null) journey = getApplication<Application>().startJourney(Event.SHARE)
    }

    fun staged(key: String) {
        journey?.staged(key)
    }

    fun finish(end: End) {
        journey?.finish(end)
        journey = null
    }

    override fun onCleared() {
        if (state == State.Idle) finish(End.CANCELLED)
    }

    sealed interface State {
        data object Idle : State

        /** Under way. No second send is started before it says how it went. */
        data object Sending : State

        /** Not sent, and why. [saidOutLoud]: said out loud already, with no sheet up to show it in. */
        class NotSent(val problem: ShareSendProblem, val saidOutLoud: Boolean = false) : State

        /**
         * Sent to the place called [place] — [waiting] in the outbox, when it waits for a connection.
         * Waiting, [carried]: WorkManager took the asking to carry the outbox of [connectionId]
         * (`INV-2955`). Not carried, the sheet stays to say so, and the asking may be made again
         * ([carryAgain]).
         */
        class Went(
            val waiting: Boolean,
            val place: String,
            val connectionId: String = "",
            val carried: Boolean = true,
            val saidOutLoud: Boolean = false,
        ) : State
    }

    var state: State by mutableStateOf(State.Idle)
        private set

    /** How many sheets are up, to show in what comes of the send. */
    private val sheetsUp = AtomicInteger(0)

    /** A sheet is up. */
    fun sheetUp() {
        sheetsUp.incrementAndGet()
    }

    /** A sheet that was up is gone. */
    fun sheetGone() {
        sheetsUp.decrementAndGet()
    }

    /** What came of a send that was not sent has been shown: it is not kept to be shown again, and a send may be started again. */
    fun seen() {
        if (state is State.NotSent) state = State.Idle
    }

    /**
     * Starts the send unless one is going or one went already. [place] is where it goes, as it is
     * named to the person. [send] runs once, to its end, and says what the send came to.
     */
    fun start(place: String, send: suspend () -> ShareSent) {
        if (state == State.Sending || state is State.Went) return
        importing()
        state = State.Sending
        viewModelScope.launch {
            val came = withContext(NonCancellable) {
                try {
                    val sent = send()
                    if (!sent.waiting) finish(End.SUCCESS)
                    State.Went(waiting = sent.waiting, place = place, connectionId = sent.connectionId, carried = sent.carried)
                } catch (err: ShareSendException) {
                    finish(when (err.problem) {
                        ShareSendProblem.CANNOT_WRITE_THERE -> End.AUTH
                        ShareSendProblem.CANNOT_START_CONVERSATION -> End.UNAVAILABLE
                        ShareSendProblem.NOT_SAVED, ShareSendProblem.REFUSED -> End.OTHER
                        else -> End.INVALID
                    })
                    State.NotSent(err.problem)
                } catch (err: Exception) {
                    // A send that stopped short of saying how it went: nothing is known to be in
                    // the outbox, and it is not left as going.
                    finish(err.journeyEnd())
                    State.NotSent(ShareSendProblem.NOT_SAVED)
                }
            }
            // With no sheet up to show it in, it is said out loud — and once: a sheet made again
            // after it is not told the same again.
            state = if (sheetsUp.get() == 0) saidOutLoud(came) else came
        }
    }

    /** Whether the outbox is being asked to carry the share again: a second asking is not started under it. */
    private var askingAgain = false

    /**
     * Asks for the outbox to be carried again, where WorkManager did not take the asking (`INV-2955`).
     * [carry] answers when that is known — it throws for nothing. Taken, what came of the send is as
     * any other's: a sheet that is up says it and closes.
     */
    fun carryAgain(carry: suspend (String) -> Boolean) {
        val went = state as? State.Went ?: return
        if (went.carried || askingAgain) return
        askingAgain = true
        viewModelScope.launch {
            val taken = carry(went.connectionId)
            askingAgain = false
            // Not taken, what came of the send stands as it was.
            if (taken) {
                val came = State.Went(went.waiting, went.place, went.connectionId, carried = true)
                state = if (sheetsUp.get() == 0) saidOutLoud(came) else came
            }
        }
    }

    /** [came], as said out loud — and says it. */
    private fun saidOutLoud(came: State): State {
        val context = getApplication<Application>()
        val said = when (came) {
            // With no sheet up there is nobody who was unlocked for it: said without the name of
            // where it went, which is what the app lock keeps off the sheet.
            is State.Went -> context.getString(
                // Not carried is said first: it is what stands, ahead of where it went or of its waiting.
                when {
                    !came.carried -> R.string.outbox_not_carried_said
                    came.waiting -> R.string.share_queued_unnamed
                    else -> R.string.share_sent_unnamed
                },
            )
            is State.NotSent -> came.problem.text(context)
            else -> return came
        }
        Toast.makeText(context, said, Toast.LENGTH_LONG).show()
        return when (came) {
            is State.Went -> State.Went(came.waiting, came.place, came.connectionId, came.carried, saidOutLoud = true)
            is State.NotSent -> State.NotSent(came.problem, saidOutLoud = true)
            else -> came
        }
    }
}

/**
 * The attempt of the activity the sheet is in, kept by it. Where the context is no activity's, one
 * of the sheet's own — as good for as long as the sheet stands.
 */
@Composable
internal fun shareSendAttempt(context: Context): ShareSendAttempt {
    val activity = context.findActivity()
    return if (activity is ViewModelStoreOwner) {
        ViewModelProvider(activity)[ShareSendAttempt::class.java]
    } else {
        remember { ShareSendAttempt(context.applicationContext as Application) }
    }
}

/**
 * What a send came to, for the outbox (`INV-2955`): whether it waits for a connection, and — waiting —
 * whether WorkManager took the asking to carry the outbox of that installation.
 */
internal class ShareSent(val waiting: Boolean, val connectionId: String = "", val carried: Boolean = true) {
    companion object {
        /** Sent, and waiting for no connection: there is no outbox to carry. */
        val GONE = ShareSent(waiting = false)
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
