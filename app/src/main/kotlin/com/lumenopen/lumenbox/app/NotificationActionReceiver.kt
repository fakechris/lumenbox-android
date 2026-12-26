package com.lumenopen.lumenbox.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import com.lumenopen.lumenbox.push.NotificationQuickAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A notification's buttons, tapped (`INV-2276`): "later" puts the notice off and nothing else — the
 * card waits in the app; allow or deny is carried out on this phone and put in the outbox. Reached
 * through a PendingIntent this app made, on its behalf by the notification manager; no other app
 * can send it anything, and it carries no words of the card.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val notice = intent.getStringExtra(LumenBoxMessagingBridge.EXTRA_NOTICE_KEY)?.takeIf { it.isNotBlank() } ?: return
        val connectionId = intent.getStringExtra(LumenBoxMessagingBridge.EXTRA_CONNECTION_ID)?.takeIf { it.isNotBlank() }
        val itemId = intent.getStringExtra(LumenBoxMessagingBridge.EXTRA_ITEM_ID)?.takeIf { it.isNotBlank() }
        when (intent.action) {
            LumenBoxMessagingBridge.ACTION_LATER -> LumenBoxMessagingBridge.cancelNotification(context, notice)
            LumenBoxMessagingBridge.ACTION_ALLOW_ONCE, LumenBoxMessagingBridge.ACTION_DENY -> {
                if (connectionId == null || itemId == null) return
                decide(context.applicationContext, notice, NotificationQuickAction(connectionId, itemId),
                    deny = intent.action == LumenBoxMessagingBridge.ACTION_DENY)
            }
        }
    }

    private fun decide(context: Context, notice: String, action: NotificationQuickAction, deny: Boolean) {
        // The receiver is gone once this returns; the system gives the answer a few seconds more.
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (NotificationQuickActions.decide(context, action, deny)) {
                    // Answered, or nothing left to answer: the notice has nothing more to say.
                    NotificationQuickActions.Outcome.ANSWERED,
                    NotificationQuickActions.Outcome.CARD_GONE,
                    -> LumenBoxMessagingBridge.cancelNotification(context, notice)

                    // Answered and saved, with nothing set to carry it: the tap is spent — a second one has
                    // nothing left to answer — so the notice goes too, and what stands is said, since the
                    // notice cannot say it.
                    NotificationQuickActions.Outcome.SAVED_NOT_CARRIED -> {
                        LumenBoxMessagingBridge.cancelNotification(context, notice)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, context.getString(R.string.notification_decision_not_carried), Toast.LENGTH_LONG).show()
                        }
                    }

                    // Left standing: it still opens the app, where the card can be answered — and must
                    // be, if the phone or the app was to be unlocked first.
                    NotificationQuickActions.Outcome.NEEDS_THE_APP,
                    NotificationQuickActions.Outcome.PHONE_LOCKED,
                    NotificationQuickActions.Outcome.NOT_DONE,
                    -> Unit
                }
            } catch (err: Exception) {
                Log.w(TAG, "decision from a notification was not carried out", err)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "NotificationAction"
    }
}
