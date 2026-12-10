package com.lumenopen.lumenbox.app

import android.Manifest
import android.app.Notification
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.security.MeAppLockController
import com.lumenopen.lumenbox.push.DisplayedNotification
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import com.lumenopen.lumenbox.push.NotificationQuickAction
import com.lumenopen.lumenbox.storage.InMemoryKeyStoreVault
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.InstallationStore
import com.lumenopen.lumenbox.transport.ApiTransport
import com.lumenopen.lumenbox.transport.TransportResponse
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A notification's buttons on a device (`INV-2276`): what the system shows, and what a tap does —
 * the real notice, the real PendingIntent, the real receiver. A notice with no card behind it is
 * all a clean phone has: the buttons that answer are on notices whose card was read on this phone
 * (`NotificationQuickActionsTest`).
 */
@RunWith(AndroidJUnit4::class)
class NotificationActionOnDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun notice(key: String, quickAction: NotificationQuickAction? = null) = DisplayedNotification(
        notificationKey = key,
        title = "Allow git push",
        body = "Nova wants to push to origin",
        isGenericFallback = false,
        redactOnLockScreen = true,
        publicLockScreenTitle = "Quick Corp",
        publicLockScreenBody = "An item needs your attention",
        deepLinkUri = LumenBoxDeepLinkRouter.buildNotificationOpenUri("test_quick", 1, inboxId = "approval:ap-1"),
        quickAction = quickAction,
    )

    private fun manager(): android.app.NotificationManager {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        return LumenBoxMessagingBridge.ensureNotificationChannel(context)
    }

    private fun android.app.NotificationManager.find(key: String) = activeNotifications.firstOrNull { it.tag == key }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!condition() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
        assertTrue(condition())
    }

    @Test
    fun aNoticeWithAQuickActionCarriesTwoButtonsOnThePrivateVersionAlone() {
        val manager = manager()
        val withButtons = notice("test_quick:1", NotificationQuickAction(connectionId = "org-none", itemId = "approval:ap-1"))
        val without = notice("test_quick:2")
        try {
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, withButtons))
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, without))
            await { manager.find(withButtons.notificationKey) != null && manager.find(without.notificationKey) != null }

            val shown = requireNotNull(manager.find(withButtons.notificationKey)).notification
            assertEquals(
                listOf(context.getString(R.string.inbox_allow_once), context.getString(R.string.notification_action_later)),
                shown.actions.map { it.title.toString() },
            )
            assertEquals(Notification.VISIBILITY_PRIVATE, shown.visibility)
            assertTrue("on a lock screen that hides content there is nothing to tap", shown.publicVersion?.actions.isNullOrEmpty())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val allow = shown.actions.filter { it.title.toString() == context.getString(R.string.inbox_allow_once) }
                assertTrue("from Android 12 on, allow once waits for the phone to be unlocked", allow.all { it.isAuthenticationRequired })
            }
            assertTrue(
                "a notice with no quick action has no buttons",
                requireNotNull(manager.find(without.notificationKey)).notification.actions.isNullOrEmpty(),
            )
        } finally {
            manager.cancel(withButtons.notificationKey, 1000)
            manager.cancel(without.notificationKey, 1000)
        }
    }

    @Test
    fun buttonsDoNotBringBackANoticeThatWasPutOff() {
        val manager = manager()
        val plain = notice("test_quick:5")
        val withButtons = plain.copy(quickAction = NotificationQuickAction(connectionId = "org-none", itemId = "approval:ap-1"))
        try {
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, plain))
            await { manager.find(plain.notificationKey) != null }
            // Put off while the card was being read.
            manager.cancel(plain.notificationKey, 1000)
            await { manager.find(plain.notificationKey) == null }

            assertTrue("nothing is put back", !LumenBoxMessagingBridge.postSystemNotification(context, withButtons, onlyIfAlreadyPosted = true))
            assertTrue("the notice stays off", manager.find(plain.notificationKey) == null)

            // And where it still stands, the buttons go onto it.
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, plain))
            await { manager.find(plain.notificationKey) != null }
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, withButtons, onlyIfAlreadyPosted = true))
            await { manager.find(plain.notificationKey)?.notification?.actions?.size == 2 }
        } finally {
            manager.cancel(plain.notificationKey, 1000)
        }
    }

    @Test
    fun laterTakesTheNoticeDown() {
        val manager = manager()
        val posted = notice("test_quick:3", NotificationQuickAction(connectionId = "org-none", itemId = "approval:ap-1"))
        try {
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, posted))
            await { manager.find(posted.notificationKey) != null }
            val later = requireNotNull(manager.find(posted.notificationKey)).notification.actions
                .first { it.title == context.getString(R.string.notification_action_later) }

            later.actionIntent.send()

            // The notice is gone after Later.
            await { manager.find(posted.notificationKey) == null }
        } finally {
            manager.cancel(posted.notificationKey, 1000)
        }
    }

    @Test
    fun allowOnceWithNoCardBehindItTakesTheNoticeDownToo() {
        val manager = manager()
        // Nothing on this phone has that card: it is gone, and the notice has nothing more to say.
        val posted = notice("test_quick:4", NotificationQuickAction(connectionId = "org-none", itemId = "approval:ap-1"))
        try {
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, posted))
            await { manager.find(posted.notificationKey) != null }
            val allow = requireNotNull(manager.find(posted.notificationKey)).notification.actions
                .first { it.title == context.getString(R.string.inbox_allow_once) }

            allow.actionIntent.send()

            // The notice is gone once there is no card to answer.
            await { manager.find(posted.notificationKey) == null }
        } finally {
            manager.cancel(posted.notificationKey, 1000)
        }
    }

    @Test
    fun theAppLockSwitchIsReadOutsideTheApp() {
        // What a notice asks before offering its button; put back the way this phone had it.
        val controller = MeAppLockController(context)
        val before = MeAppLockController.lockIsOn(context)
        try {
            controller.disable()
            assertFalse("off is off outside the app too", MeAppLockController.lockIsOn(context))
            controller.enable()
            assertTrue("on is on outside the app too", MeAppLockController.lockIsOn(context))
        } finally {
            if (before) controller.enable() else controller.disable()
        }
    }

    @Test
    fun aWakeWhoseInboxCannotBeReadIsOfferedNothing() = runBlocking {
        val root = Files.createTempDirectory("lumenbox-quick-action").toFile()
        try {
            val store = InstallationStore(InMemoryKeyStoreVault(), File(root, "store"))
            val connection = InstallationConnection(
                id = "org-q",
                connId = "c_q",
                kind = InstallationConnection.Kind.ORGANISATION,
                displayName = "Quick Corp",
                serverOriginOrRelayUrl = "https://quick.lumenbox.example",
            )
            store.addConnection(connection)
            val refusing = ApiTransport { req ->
                TransportResponse(403, body = """{"code":"forbidden","error":"Not yours to read."}""".toByteArray(StandardCharsets.UTF_8))
            }

            assertNull(NotificationQuickActions.forWake(store, connection, refusing, "approval:ap-1"))
        } finally {
            root.deleteRecursively()
        }
    }
}
