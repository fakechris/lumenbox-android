package com.lumenopen.lumenbox.app

import com.lumenopen.lumenbox.app.i18n.RepoRoot
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element

/**
 * How a notification's buttons are wired into the app (`INV-2276`), read off the manifest and the
 * source. What runs is tested where it lives; this is whether the pieces are joined the way the
 * person needs them to be — the receiver reachable by nobody, both ways a wake is enriched asking
 * for the action, and no button anywhere but on a notice that has one.
 */
class NotificationActionWiringTest {
    private val app = "app/src/main/kotlin/com/lumenopen/lumenbox/app"
    private val manifest: Element = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(RepoRoot.path.resolve("app/src/main/AndroidManifest.xml").toFile()).documentElement

    private fun read(path: String): String = RepoRoot.path.resolve(path).toFile().readText()

    private fun attributesOf(element: Element, name: String): String? = element.attributes.getNamedItem(name)?.nodeValue

    @Test
    fun `the receiver of a button's tap is reachable by nobody but this app`() {
        val receivers = manifest.getElementsByTagName("receiver").let { list -> (0 until list.length).map { list.item(it) as Element } }
        val receiver = assertEquals(1, receivers.size, "one receiver").let { receivers.single() }
        assertEquals(".NotificationActionReceiver", attributesOf(receiver, "android:name"))
        assertEquals("false", attributesOf(receiver, "android:exported"), "no other app can send it anything")
        assertEquals(0, receiver.getElementsByTagName("intent-filter").length, "and it answers no intent of anyone's but the buttons'")
    }

    @Test
    fun `both ways a wake is enriched ask whether its card may be answered from the notice, and whether the app lock is off`() {
        val asking = "quickActionFor = { connection, transport, itemId ->"
        val to = "NotificationQuickActions.forWake(store, connection, transport, itemId, appLockOn = MeAppLockController.lockIsOn("
        val imported = "import com.lumenopen.lumenbox.app.security.MeAppLockController"
        val service = read("$app/LumenBoxMessagingService.kt")
        assertTrue(service.contains(asking) && service.contains(to) && service.contains(imported), "the service that handles a native wake")
        assertTrue(service.contains("MeAppLockController.lockIsOn(appCtx)"), "read on the service's own context")
        val fcm = read("app/src/gmsRelease/kotlin/com/lumenopen/lumenbox/app/LumenBoxFcmService.kt")
        assertTrue(fcm.contains(asking) && fcm.contains(to) && fcm.contains(imported), "the worker that enriches an FCM wake")
        assertTrue(fcm.contains("MeAppLockController.lockIsOn(applicationContext)"), "read on the worker's own context")
    }

    @Test
    fun `allow once answers only on an unlocked phone, and under no app lock`() {
        val service = read("$app/LumenBoxMessagingService.kt")
        val button = service.substringAfter("val label = if (answers)")
        assertTrue(button.contains("if (answers && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAuthenticationRequired(true)"), "from Android 12 on the system asks for the phone's credential before the tap goes through")
        assertEquals(1, Regex("""setAuthenticationRequired\(""").findAll(service).count(), "set in one place alone: for the button that answers")
        val actions = read("$app/NotificationQuickActions.kt")
        assertTrue(actions.contains("Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&"), "before that nothing asked")
        assertTrue(actions.contains("?.isDeviceLocked == true"))
        assertTrue(actions.contains("if (phoneLocked) return Outcome.PHONE_LOCKED"))
        assertTrue(actions.contains("appLockOn = MeAppLockController.lockIsOn(app)"), "and the tap asks again whether the app lock is on")
        assertTrue(actions.contains("if (appLockOn) return Outcome.NEEDS_THE_APP"))
        assertTrue(actions.contains("if (appLockOn) return null"), "as the wake did")
        val lock = read("$app/security/MeAppLockController.kt")
        val written = "prefs.edit().putBoolean(ENABLED_KEY, true).apply()"
        val readWhereWritten = "context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(ENABLED_KEY, false)"
        assertTrue(lock.contains(written), "where the Me tab's switch writes it")
        assertTrue(lock.substringAfter("fun lockIsOn(context: Context): Boolean =").trim().substringBefore('\n').contains(readWhereWritten), "and what the notice asks reads it from there")
    }

    @Test
    fun `buttons go on a notice only when it has a quick action, on the private version alone`() {
        val service = read("$app/LumenBoxMessagingService.kt")
        val added = Regex("""(\w+)\.addAction\(""").findAll(service).map { it.groupValues[1] }.toList()
        assertEquals(listOf("builder", "builder"), added, "two buttons, both on the notice the person sees when the phone is unlocked")
        assertTrue(service.contains("displayed.quickAction?.let { quickAction ->"), "and only a notice that has one")
        assertTrue(service.contains("R.string.inbox_allow_once"), "allow once is the inbox's own words")
        assertTrue(service.contains("R.string.notification_action_later"))
    }

    @Test
    fun `later only puts the notice off, and allow once takes it down only once it is answered`() {
        val receiver = read("$app/NotificationActionReceiver.kt")
        assertTrue(receiver.contains("LumenBoxMessagingBridge.ACTION_LATER -> LumenBoxMessagingBridge.cancelNotification(context, notice)"))
        val afterTap = receiver.substringAfter("when (NotificationQuickActions.allowOnce(context, action))")
        val outcomes = Regex("""Outcome\.(\w+)""")
        val notCarried = "NotificationQuickActions.Outcome.SAVED_NOT_CARRIED -> {"
        val takenDown = afterTap.substringBefore(notCarried)
        val leftStanding = afterTap.substringAfter(notCarried).substringBefore("-> Unit")
        assertEquals(
            listOf("ALLOWED", "CARD_GONE"),
            outcomes.findAll(takenDown).map { it.groupValues[1] }.toList(),
            "only an answered card, or none left, takes the notice down",
        )
        assertTrue(
            afterTap.contains("$notCarried\n                        LumenBoxMessagingBridge.cancelNotification(context, notice)\n"),
            "and so does one answered and saved with nothing set to carry it yet: a second tap has nothing left to answer",
        )
        assertEquals(listOf("NEEDS_THE_APP", "PHONE_LOCKED", "NOT_DONE"), outcomes.findAll(leftStanding).map { it.groupValues[1] }.toList(), "what was not answered leaves the notice, which opens the app")
        assertFalse(receiver.contains("dismissItem"), "later is not an answer: the card waits in the app")
    }

    @Test
    fun `the first button answers and is held for an unlocked phone, the second only puts the notice off`() {
        val service = read("$app/LumenBoxMessagingService.kt")
        val added = Regex("""notificationAction\(context, ACTION_(\w+), REQUEST_\w+, displayed\.notificationKey, quickAction, answers = (true|false)\)""")
            .findAll(service).map { "${it.groupValues[1]}=${it.groupValues[2]}" }.toList()
        assertEquals(listOf("ALLOW_ONCE=true", "LATER=false"), added)
        assertTrue(service.contains("val label = if (answers) R.string.inbox_allow_once else R.string.notification_action_later"), "allow once is the inbox's own words")
    }

    @Test
    fun `the buttons go onto a notice that still stands, and do not put back one that was put off`() {
        val service = read("$app/LumenBoxMessagingService.kt")
        assertTrue(
            service.contains("LumenBoxMessagingBridge.postSystemNotification(appCtx, displayed, onlyIfAlreadyPosted = displayed.quickAction != null)"),
            "they are an update to a notice that is there: one put off meanwhile stays off",
        )
        val actions = read("$app/NotificationQuickActions.kt")
        assertTrue(actions.contains("InboxCache.views(store.openOfflineStore(action.connectionId))"), "the card is looked for in a cache that opened")
        assertTrue(
            actions.contains("return if (store.findById(action.connectionId) == null) Outcome.CARD_GONE else Outcome.NOT_DONE"),
            "one that will not open has not said the card is gone",
        )
    }

    @Test
    fun `the posting lambda stays the coordinator's last parameter`() {
        // The FCM paths hand it as a trailing lambda (see LumenBoxFcmService), and that source set is
        // compiled by CI alone: were another parameter to come after it, the lambda would go there.
        val coordinator = read("core/src/main/kotlin/com/lumenopen/lumenbox/push/WakeNotificationCoordinator.kt")
        val parameters = coordinator.substringAfter("class WakeNotificationCoordinator(").substringBefore("\n) {")
        val last = parameters.lineSequence().map { it.trim() }.last { it.isNotEmpty() && !it.startsWith("/*") && !it.startsWith("*") }
        assertTrue(last.startsWith("private val postOrUpdateNotification:"), "the last parameter is: $last")
    }
}
