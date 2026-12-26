package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.app.health.End
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.lumenopen.lumenbox.app.health.showRecovery
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.lumenopen.lumenbox.app.AppInstallationStore
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.security.LockCredentialAsker
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.sync.OutboundSyncWorker
import com.lumenopen.lumenbox.app.ui.MeAppearanceState
import com.lumenopen.lumenbox.app.ui.MeTheme
import com.lumenopen.lumenbox.conversation.ConversationAndBoardCoordinator
import com.lumenopen.lumenbox.conversation.ConversationStartMode
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.me.AppLockEvent
import com.lumenopen.lumenbox.share.RawShare
import com.lumenopen.lumenbox.share.ShareDraft
import com.lumenopen.lumenbox.share.ShareIntake
import com.lumenopen.lumenbox.share.ShareIntakeSender
import com.lumenopen.lumenbox.share.ShareLimits
import com.lumenopen.lumenbox.share.ShareSendException
import com.lumenopen.lumenbox.share.ShareSendProblem
import com.lumenopen.lumenbox.share.ShareSendState
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "ShareReceiver"

/**
 * What another app's share opens (`INV-2276`): [ShareIntakeSheet] over the app the person shared
 * from, and nothing of this one behind it. An intent that is not a share closes it at once. With
 * the app lock on, the sheet asks for the phone's credential before it reads a byte of the share
 * or names an agent — and again each time it comes back from the background, as the app itself
 * does (`INV-2763`): a sheet left unlocked would name agents and send without a credential to
 * whoever came back to it.
 */
class ShareReceiverActivity : ComponentActivity() {
    /** Made as the activity is built, as a launcher must be. */
    private val lockCredential = LockCredentialAsker(this)

    /** The app lock, driven by this activity's own going and coming as the main activity drives its own. */
    private val appLock: MeAppLockController by lazy { MeAppLockController(applicationContext) }
    private var started = false

    private var recovering = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // That it is a share at all is all that is asked of the intent while the app may be locked
        // (`INV-2763`): what was shared is taken out of it only once the sheet is not covered.
        if (!ShareIntakeReader.isAShare(intent)) {
            finish()
            return
        }
        recovering = showRecovery()
        if (recovering) return
        setContent {
            MeTheme(MeAppearanceState(applicationContext)) {
                ShareReceiver(
                    share = { ShareIntakeReader.read(intent) },
                    locked = appLock.snapshot.covered,
                    unlock = { unlockWith() },
                    onDone = { finish() },
                )
            }
        }
    }

    override fun onStart() {
        // Set before super.onStart() so an API 28 confirm-credential result delivered during
        // ON_START sees the sheet as started.
        started = true
        super.onStart()
        if (recovering) return
        // The lock as it stands now, before the sheet is covered for this return: it may have been
        // switched in the app while the sheet was away — the person went into the app from the
        // sheet — through a controller of the app's own, which this one is told nothing of.
        appLock.refresh(applicationContext)
        // Covered on every start: the first one, before anything of the share is read, and each
        // return from the background — which asks again, since the sheet is uncovered only on the
        // sheet's own side of that asking.
        appLock.onEvent(AppLockEvent.OPENED)
    }

    override fun onStop() {
        if (recovering) return super.onStop()
        started = false
        appLock.onEvent(AppLockEvent.WENT_TO_BACKGROUND)
        super.onStop()
    }

    /**
     * Asks the phone's credential and uncovers the sheet on a success that lands while the sheet is
     * at the front. A success that lands after the sheet stopped uncovers nothing: the sheet stays
     * covered, and asks again on return — the app's own rule (`MainActivity`). [credential] is the
     * system's asking; a test answers in its place.
     */
    internal suspend fun unlockWith(credential: suspend () -> Boolean = lockCredential::ask): Boolean {
        if (!credential()) return false
        if (started) appLock.unlock()
        return !appLock.snapshot.covered
    }
}

/**
 * The sheet's life with the share: nothing of the share is read while the app is locked ([locked],
 * as the activity holds it) — not the words the intent carries; once it is not, they are taken out
 * of it, the share is read and judged, and this phone's own caches say where it may go. What is
 * sent goes into this phone's outbox, and the sheet closes over the app that shared.
 */
@Composable
internal fun ShareReceiver(share: () -> RawShare?, locked: Boolean, unlock: suspend () -> Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val attempt = shareSendAttempt(context)
    var stage by remember { mutableStateOf<ShareStage>(ShareStage.Looking) }
    // Each time the person asks to have it looked at again.
    var tries by remember { mutableIntStateOf(0) }
    // A place that is not as the sheet said it was is looked at again as soon as there is a sheet with
    // somewhere to send to look at. Told of it while the share is still being read — made again under
    // its send — it waits for that, and is acted on once.
    var lookAgainWhenReady by remember { mutableStateOf(false) }
    LaunchedEffect(stage, lookAgainWhenReady, locked) {
        val ready = stage as? ShareStage.Ready
        // Only to a sheet that is not covered: the places name agents, which the app lock keeps off it.
        if (!locked && lookAgainWhenReady && ready != null) {
            // The places are read before the asking is cleared. Cleared first, the recomposition that
            // starts would cancel the reading, and the sheet would keep the places the send found wrong.
            try {
                stage = ShareIntakeSession.lookAgain(AppInstallationStore.get(context.applicationContext), ready)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                // The places could not be read again: the sheet keeps those it had, and the send's own
                // reading of them says what is wrong when the person tries again.
                Log.w(TAG, "the places could not be looked at again", err)
            }
            lookAgainWhenReady = false
        }
    }
    // Uncovered after being covered — the sheet went to the background and came back — the share
    // is not read again: it was read, and what it is does not change under a cover.
    LaunchedEffect(locked, tries) {
        if (!locked && stage === ShareStage.Looking) {
            // What was shared is taken out of the intent here, and not before: while the sheet is
            // covered, nothing of the share is read.
            attempt.importing()
            val raw = share()
            if (raw == null) {
                attempt.finish(End.INVALID)
                onDone()
                return@LaunchedEffect
            }
            stage = try {
                ShareIntakeSession.look(context.applicationContext, AppInstallationStore.get(context.applicationContext), raw)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                // Not that this phone has nothing on it: it may. What it has could not be read,
                // and the sheet offers to look again.
                Log.w(TAG, "the share could not be read", err)
                ShareStage.NotRead
            }
            when (val result = stage) {
                ShareStage.NotConnected -> attempt.finish(End.AUTH)
                ShareStage.NotRead -> attempt.finish(End.UNAVAILABLE)
                is ShareStage.Ready -> if (result.draft.isEmpty) attempt.finish(End.INVALID)
                ShareStage.Looking -> Unit
            }
        }
    }
    ShareIntakeSheet(
        stage = stage,
        locked = locked,
        onUnlock = unlock,
        onOpenApp = {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            onDone()
        },
        onSend = { choice, message ->
            val ready = stage as? ShareStage.Ready ?: throw IllegalStateException("nothing was read to send")
            ShareIntakeSession.send(
                context = context.applicationContext,
                store = AppInstallationStore.get(context.applicationContext),
                connectionId = ready.connectionId,
                choice = choice,
                message = message,
                draft = ready.draft,
                onStaging = attempt::staged,
            )
        },
        // WorkManager would not take the asking to carry the outbox (`INV-2955`): asked again on the person's word.
        onCarryAgain = { connectionId -> OutboundSyncWorker.carryOutbox(context.applicationContext, connectionId) },
        onLookAgain = {
            // The send found the place picked to be other than as the sheet said it. Nothing was
            // staged: the places are read again, the sheet says it, and the person sends again.
            lookAgainWhenReady = true
        },
        onRetry = {
            // As the person asks: looked at again from the start.
            stage = ShareStage.Looking
            tries += 1
        },
        onDone = onDone,
    )
}

/**
 * What the share sheet does on this phone apart from showing it (`INV-2276`): reads what was
 * shared and who could take it, and stages the share for where it goes. Nothing here asks the
 * server. A share comes from another app, which is waited on, so everything goes into the
 * outbox and [OutboundSyncWorker] carries it — online or not.
 */
internal object ShareIntakeSession {
    /**
     * The share as this phone makes of it, and where it may go — the installation the person is on,
     * or the only one there is. [ShareStage.NotConnected] when there is none,
     * [ShareStage.NotRead] when there is one and what this phone has of it will not be read.
     *
     * What was handed over is asked of what sent it one thing at a time, and only of what may still
     * go on ([ShareIntake.planInOrder]): a link, a thing refused by its address, or one past what a
     * message carries is not opened to be learned of. Nothing of the share is read before there is
     * somewhere it could go.
     */
    suspend fun look(context: Context, store: InstallationStore, raw: RawShare): ShareStage = withContext(Dispatchers.IO) {
        val where = places(store)
        val there = where as? Places.There
            ?: return@withContext if (where == Places.NotRead) ShareStage.NotRead else ShareStage.NotConnected
        val resolver = context.contentResolver
        val limits = ShareLimits()
        val plan = ShareIntake.planInOrder(
            share = raw,
            ownAuthorities = ShareIntakeReader.ownAuthorities(context),
            privateDirectories = ShareIntakeReader.privateDirectories(context),
            limits = limits,
            describe = { ShareIntakeReader.describe(resolver, it) },
        )
        val draft = ShareIntake.assemble(
            plan,
            // One file after the other, each within what the share has room for left: ten files of
            // the largest size a file may be are not all held in memory to have seven refused.
            ShareIntake.readWithin(plan, limits) { stream, room, over ->
                ShareIntakeReader.read(resolver, stream, limits, room, over)
            },
            limits,
        )
        ShareStage.Ready(
            connectionId = there.connectionId,
            targets = there.targets,
            draft = draft,
        )
    }

    /** Where a share may go on this phone — or why that is not to be said. */
    internal sealed interface Places {
        data object NoInstallation : Places

        /** There is an installation, and what this phone has of it will not be read. */
        data object NotRead : Places

        class There(val connectionId: String, val targets: ShareTargets) : Places
    }

    /**
     * Where a share may go, from what this phone has of the installation in its cache: the
     * installation the person is on, or the only one there is. A cache that will not be read is said
     * as that ([Places.NotRead]), and not as a phone with nothing on it, which would have the person
     * pair again for nothing. The send decides where a share goes from the same cache, as it is then.
     */
    internal fun places(store: InstallationStore): Places {
        val connection = store.activeInstallationId.value?.let(store::findById)
            ?: store.listConnections().firstOrNull()
            ?: return Places.NoInstallation
        return placesOf(store, connection)
    }

    /**
     * [places] of one installation in particular: the one a sheet has a share read for, though the
     * person has switched to another since. Null when it is gone from this phone.
     */
    internal fun placesOf(store: InstallationStore, connectionId: String): Places? = store.findById(connectionId)?.let { placesOf(store, it) }

    private fun placesOf(store: InstallationStore, connection: InstallationConnection): Places = try {
        Places.There(connection.id, targetsOf(store, connection))
    } catch (err: Exception) {
        Places.NotRead
    }

    /**
     * The sheet's places for a share that was read already, as they are now — for when a send found
     * the place picked to be one the other members can read, or one this credential may no longer
     * write in, neither of which the sheet said when it was made. What was shared is not read again.
     *
     * Of the installation the share was read for, whoever the person is on now. Nowhere new to say —
     * the installation gone from this phone, or its cache not to be read — and the places stay as
     * the sheet had them, as [look] keeps what it read. The send is refused for as long as they are
     * wrong: gone, there is nowhere to put the share; unreadable, the send's own reading of the cache
     * fails, and that is said as not saved.
     */
    suspend fun lookAgain(store: InstallationStore, ready: ShareStage.Ready): ShareStage.Ready = withContext(Dispatchers.IO) {
        ShareStage.Ready(
            connectionId = ready.connectionId,
            targets = (placesOf(store, ready.connectionId) as? Places.There)?.targets ?: ready.targets,
            draft = ready.draft,
        )
    }

    /**
     * Stages the share for [choice], and says whether it waits for a connection — when it does, the
     * outbox is set going for that installation, and said as carried only where WorkManager took the
     * asking (`INV-2955`).
     *
     * The place is taken as it is at the send, not only as the sheet had it: a share that would go
     * to an organisation's main conversation the sheet did not say so has nothing staged for it
     * ([ShareSendProblem.OTHERS_CAN_READ_NOW]).
     */
    suspend fun send(
        context: Context,
        store: InstallationStore,
        connectionId: String,
        choice: ShareChoice,
        message: String,
        draft: ShareDraft,
        onStaging: (String) -> Unit = {},
    ): ShareSent = withContext(Dispatchers.IO) {
        val files = context.resources.getQuantityString(R.plurals.share_files, draft.attachments.size, draft.attachments.size)
        val outcome = try {
            // The installation as it is on this phone: gone, there is nowhere this could be put.
            val connection = store.findById(connectionId) ?: throw ShareSendException(ShareSendProblem.NOT_SAVED)
            ShareIntakeSender(chat(store, connectionId), light(store, connectionId), isOrganisation = connection.kind == InstallationConnection.Kind.ORGANISATION, onStaging = onStaging)
                .send(
                    target = choice.target(),
                    text = message,
                    // What the sheet said of who reads the place, as the sheet's list had it. The send
                    // decides where the share goes and who reads it together, and holds this to it.
                    saidOthersRead = choice.seenByOtherMembers,
                    attachments = draft.attachments,
                    blankText = files,
                )
        } catch (err: CancellationException) {
            throw err
        } catch (err: ShareSendException) {
            throw err
        } catch (err: Exception) {
            throw ShareSendException(ShareSendProblem.NOT_SAVED, err)
        }
        val waiting = outcome.state == ShareSendState.WAITING_FOR_CONNECTION
        val carried = !waiting || OutboundSyncWorker.carryOutbox(context.applicationContext, connectionId)
        ShareSent(waiting = waiting, connectionId = connectionId, carried = carried)
    }

    /** The coordinators work on this phone alone: no transport is ever handed to them. */
    private fun chat(store: InstallationStore, connectionId: String) =
        ConversationAndBoardCoordinator(connectionId = connectionId, store = store, transportProvider = { null })

    private fun light(store: InstallationStore, connectionId: String) =
        LightManagementCoordinator(connectionId = connectionId, store = store, transportProvider = { null })

    /**
     * Where a share may go, from what this phone has of the installation in its cache. The send
     * decides where a share to an agent goes from the same cache, as it is then.
     */
    private fun targetsOf(store: InstallationStore, connection: InstallationConnection): ShareTargets = ShareTargets.of(
        agents = light(store, connection.id).readCachedAgents(),
        conversations = chat(store, connection.id).readCachedConversations(),
        startsInMainConversation = light(store, connection.id).conversationStartMode() == ConversationStartMode.SEND_TO_AGENT,
        isOrganisation = connection.kind == InstallationConnection.Kind.ORGANISATION,
    )
}
