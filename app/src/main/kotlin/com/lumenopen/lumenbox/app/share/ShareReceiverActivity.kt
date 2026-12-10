package com.lumenopen.lumenbox.app.share

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
    private var startedOnce = false
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = ShareIntakeReader.read(intent)
        if (raw == null) {
            finish()
            return
        }
        setContent {
            MeTheme(MeAppearanceState(applicationContext)) {
                ShareReceiver(
                    raw = raw,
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
        // Covered from the first start, before anything of the share is read; a start after the
        // background is a coming back, and the sheet is covered then, to be asked again.
        appLock.onEvent(
            if (startedOnce) {
                AppLockEvent.CAME_BACK
            } else {
                startedOnce = true
                AppLockEvent.OPENED
            },
        )
    }

    override fun onStop() {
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
 * The sheet's life with the share: nothing is read while the app is locked ([locked], as the
 * activity holds it); once it is not, the share is read and judged, and this phone's own caches
 * say where it may go. What is sent goes into this phone's outbox, and the sheet closes over the
 * app that shared.
 */
@Composable
internal fun ShareReceiver(raw: RawShare, locked: Boolean, unlock: suspend () -> Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    var stage by remember { mutableStateOf<ShareStage>(ShareStage.Looking) }
    // Uncovered after being covered — the sheet went to the background and came back — the share
    // is not read again: it was read, and what it is does not change under a cover.
    LaunchedEffect(locked) {
        if (!locked && stage === ShareStage.Looking) {
            stage = try {
                ShareIntakeSession.look(context.applicationContext, AppInstallationStore.get(context.applicationContext), raw)
            } catch (err: CancellationException) {
                throw err
            } catch (err: Exception) {
                Log.w(TAG, "the share could not be read", err)
                ShareStage.NotConnected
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
            )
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
     * The share as this phone makes of it, and where it may go: the installation the person is on,
     * or the only one there is. [ShareStage.NotConnected] when there is none.
     */
    suspend fun look(context: Context, store: InstallationStore, raw: RawShare): ShareStage = withContext(Dispatchers.IO) {
        val connection = store.activeInstallationId.value?.let(store::findById)
            ?: store.listConnections().firstOrNull()
            ?: return@withContext ShareStage.NotConnected
        val resolver = context.contentResolver
        val limits = ShareLimits()
        val plan = ShareIntake.plan(
            share = raw.copy(streams = raw.streams.map { ShareIntakeReader.describe(resolver, it) }),
            ownAuthorities = ShareIntakeReader.ownAuthorities(context),
            privateDirectories = ShareIntakeReader.privateDirectories(context),
            limits = limits,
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
            connectionId = connection.id,
            targets = ShareTargets.of(
                agents = light(store, connection.id).readCachedAgents(),
                conversations = chat(store, connection.id).readCachedConversations(),
                startsInMainConversation = light(store, connection.id).conversationStartMode() == ConversationStartMode.SEND_TO_AGENT,
                isOrganisation = connection.kind == InstallationConnection.Kind.ORGANISATION,
            ),
            draft = draft,
        )
    }

    /**
     * Stages the share for [choice]. Answers whether it waits for a connection — when it does, the
     * outbox is set going for that installation.
     */
    suspend fun send(
        context: Context,
        store: InstallationStore,
        connectionId: String,
        choice: ShareChoice,
        message: String,
        draft: ShareDraft,
    ): Boolean = withContext(Dispatchers.IO) {
        val files = context.resources.getQuantityString(R.plurals.share_files, draft.attachments.size, draft.attachments.size)
        val outcome = try {
            ShareIntakeSender(chat(store, connectionId), light(store, connectionId))
                .send(target = choice.target(), text = message, attachments = draft.attachments, blankText = files)
        } catch (err: CancellationException) {
            throw err
        } catch (err: ShareSendException) {
            throw err
        } catch (err: Exception) {
            throw ShareSendException(ShareSendProblem.NOT_SAVED, err)
        }
        val waiting = outcome.state == ShareSendState.WAITING_FOR_CONNECTION
        if (waiting) OutboundSyncWorker.enqueueForConnection(context, connectionId)
        waiting
    }

    /** The coordinators work on this phone alone: no transport is ever handed to them. */
    private fun chat(store: InstallationStore, connectionId: String) =
        ConversationAndBoardCoordinator(connectionId = connectionId, store = store, transportProvider = { null })

    private fun light(store: InstallationStore, connectionId: String) =
        LightManagementCoordinator(connectionId = connectionId, store = store, transportProvider = { null })
}
