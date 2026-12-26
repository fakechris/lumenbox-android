package com.lumenopen.lumenbox.app

import android.app.KeyguardManager
import android.content.Context
import android.os.Build
import android.util.Log
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.app.sync.OutboundSyncWorker
import com.lumenopen.lumenbox.contract.ApprovalGrantScope
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.InboxCache
import com.lumenopen.lumenbox.inbox.NeedsYouInboxCoordinator
import com.lumenopen.lumenbox.inbox.ToolApprovalDecision
import com.lumenopen.lumenbox.push.NotificationQuickAction
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import kotlinx.coroutines.CancellationException

private const val TAG = "NotificationAction"

/**
 * A notification's quick action on this phone (`INV-2276`): whether the card a wake names may be
 * answered from its notification, and carrying allow or deny out when it is tapped.
 */
internal object NotificationQuickActions {

    /**
     * Whether the inbox item a wake names may be allowed once from its notification. The inbox is
     * read again first — a wake arrives before this phone has the card — and the card is asked,
     * not the wake's summary: what may be done with a card is its own `actions`. Null whenever that
     * cannot be known: nothing is offered, and the notice opens the app as every notice does.
     *
     * With the app lock on nothing is offered and nothing is read for it: answering is left to the
     * app, which asks for the credential first — as it does for a card that needs a proof.
     */
    suspend fun forWake(
        store: InstallationStore,
        connection: InstallationConnection,
        transport: ApiTransport,
        itemId: String,
        appLockOn: Boolean = false,
    ): NotificationQuickAction? {
        if (appLockOn) return null
        return try {
            NeedsYouInboxCoordinator(connectionId = connection.id, store = store, transportProvider = { transport })
                .refreshInbox(transport = transport, session = connection)
            NotificationQuickAction.forCard(connection.id, cardOf(store, connection.id, itemId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            Log.w(TAG, "the inbox could not be read for a notification's action", err)
            null
        }
    }

    /** Allow or deny, tapped on a notification. What came of it decides what becomes of the notice. */
    suspend fun decide(context: Context, action: NotificationQuickAction, deny: Boolean): Outcome = try {
        val app = context.applicationContext
        // From Android 12 on, the button goes to the system as needing an unlocked phone and it asks
        // before letting the tap through; before that nothing asked, so it is looked at here.
        val phoneLocked = Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        decide(
            store = AppInstallationStore.get(app),
            action = action,
            deny = deny,
            appLockOn = MeAppLockController.lockIsOn(app),
            phoneLocked = phoneLocked,
        ) { connectionId ->
            OutboundSyncWorker.carryOutbox(app, connectionId)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (err: Exception) {
        Log.w(TAG, "decision from a notification could not be put in the outbox", err)
        Outcome.NOT_DONE
    }

    /**
     * The approval is looked up in the cache and asked again, as it was when the action was
     * offered: the card may have changed while the notice waited. It then goes into the outbox —
     * nothing is asked of the server here — and [setOutboxGoing] makes the outbox go for that
     * installation, saying whether WorkManager took the asking (`INV-2955`).
     */
    internal suspend fun decide(
        store: InstallationStore,
        action: NotificationQuickAction,
        appLockOn: Boolean = false,
        phoneLocked: Boolean = false,
        deny: Boolean = false,
        setOutboxGoing: suspend (String) -> Boolean,
    ): Outcome {
        // The app's credential, and on an older system the phone's, are the app's to ask for.
        if (phoneLocked) return Outcome.PHONE_LOCKED
        if (appLockOn) return Outcome.NEEDS_THE_APP
        // The cache must open for its word to count: one that will not has not said the card is gone.
        // An installation no longer on this phone has nothing left to answer.
        val cached = try {
            InboxCache.views(store.openOfflineStore(action.connectionId))
        } catch (err: Exception) {
            return if (store.findById(action.connectionId) == null) Outcome.CARD_GONE else Outcome.NOT_DONE
        }
        val card = cached.firstOrNull { it.id == action.itemId }
        val approval = card as? InboxDecisionItem.ToolApproval ?: return Outcome.CARD_GONE
        val offered = NotificationQuickAction.forCard(action.connectionId, card) ?: return Outcome.NEEDS_THE_APP
        if (deny && !offered.canDeny) return Outcome.NEEDS_THE_APP
        val decision = if (deny) ToolApprovalDecision.Deny() else ToolApprovalDecision.Allow(ApprovalGrantScope.ONCE)
        // No transport and no authenticator: a proof can never be made here, and none is needed.
        val delivered = NeedsYouInboxCoordinator(connectionId = action.connectionId, store = store, transportProvider = { null })
            .submitToolApproval(approval, decision)
        // In the outbox: said as going only where WorkManager took the asking to carry it.
        if (!delivered && !setOutboxGoing(action.connectionId)) return Outcome.SAVED_NOT_CARRIED
        return Outcome.ANSWERED
    }

    private fun cardOf(store: InstallationStore, connectionId: String, itemId: String): InboxDecisionItem? =
        NeedsYouInboxCoordinator.readCachedItemsOf(store, connectionId).firstOrNull { it.id == itemId }

    /** What came of "allow once" tapped on a notification. */
    enum class Outcome {
        /** In the outbox, going when the installation can be reached. */
        ANSWERED,

        /**
         * In the outbox, and WorkManager would not take the asking to carry it (`INV-2955`): nothing is
         * set to go. It goes when the person next syncs in the app.
         */
        SAVED_NOT_CARRIED,

        /** The card is gone: answered elsewhere, or no longer this phone's to see. */
        CARD_GONE,

        /** The card now needs the app: a proof, or it no longer offers a single allow. The app lock is on. */
        NEEDS_THE_APP,

        /** The tap came while the phone was locked, on a system that does not ask first. Nothing was sent. */
        PHONE_LOCKED,

        /** This phone's storage did not take it. Nothing was sent. */
        NOT_DONE,
    }
}
