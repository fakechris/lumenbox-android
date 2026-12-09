package com.lumenopen.lumenbox.app

import android.Manifest
import android.app.Notification
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.push.DisplayedNotification
import com.lumenopen.lumenbox.push.LumenBoxDeepLinkRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WakeNotificationOnDeviceTest {
    @Test
    fun enrichmentReplacesOnlyItsOwnNoticeAndNeverRevivesADismissedOne() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = LumenBoxMessagingBridge.ensureNotificationChannel(context)
        fun notice(seq: Long, item: String? = null) = DisplayedNotification(
            notificationKey = "test_org:$seq",
            title = "Wake fixture",
            body = item ?: "Waiting",
            isGenericFallback = item == null,
            deepLinkUri = LumenBoxDeepLinkRouter.buildNotificationOpenUri("test_org", seq, inboxId = item),
        )
        val first = notice(123)
        val second = notice(124)
        fun find(notice: DisplayedNotification) = manager.activeNotifications.firstOrNull { it.tag == notice.notificationKey }
        try {
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, first))
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, second))
            await { find(first) != null && find(second) != null }
            val firstFallback = requireNotNull(find(first))
            val secondIntent = find(second)?.notification?.contentIntent
            assertNotNull(secondIntent)
            assertNotEquals(firstFallback.notification.contentIntent, secondIntent)

            val enriched = notice(123, "approval-exact")
            assertTrue(LumenBoxMessagingBridge.postSystemNotification(context, enriched, onlyIfAlreadyPosted = true))
            await { find(first)?.notification?.extras?.getCharSequence(Notification.EXTRA_TEXT) == enriched.body }
            assertEquals(firstFallback.id, find(enriched)?.id)
            assertEquals(secondIntent, find(second)?.notification?.contentIntent)

            manager.cancel(firstFallback.tag, firstFallback.id)
            await { find(first) == null }
            assertFalse(LumenBoxMessagingBridge.postSystemNotification(context, enriched, onlyIfAlreadyPosted = true))
        } finally {
            for (notification in manager.activeNotifications.filter { it.tag in setOf(first.notificationKey, second.notificationKey) }) {
                manager.cancel(notification.tag, notification.id)
            }
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!condition() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25)
        assertTrue(condition())
    }
}
