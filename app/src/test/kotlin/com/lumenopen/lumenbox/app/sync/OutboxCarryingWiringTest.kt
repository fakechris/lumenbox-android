package com.lumenopen.lumenbox.app.sync

import com.lumenopen.lumenbox.app.i18n.RepoRoot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * How every place that asks for the outbox reads WorkManager's answer (`INV-2955`), read off the
 * source. What runs is tested where it lives; this is that no place is left that takes the asking
 * as taken without being told so.
 */
class OutboxCarryingWiringTest {
    private val main = "app/src/main/kotlin/com/lumenopen/lumenbox/app"

    private fun read(path: String): String = RepoRoot.path.resolve(path).toFile().readText()

    private fun between(text: String, from: String, to: String): String = text.substring(text.indexOf(from), text.indexOf(to, text.indexOf(from)))

    private fun times(text: String, part: String): Int = Regex(Regex.escape(part)).findAll(text).count()

    /** Every line of the app's own code that says [part], as `File.kt: the line`. */
    private fun linesSaying(part: String): List<String> =
        RepoRoot.path.resolve(main).toFile().walkTopDown().filter { it.extension == "kt" }.sorted()
            .flatMap { file -> file.readLines().filter { it.contains(part) }.map { "${file.name}: ${it.trim()}" } }.toList()

    @Test
    fun `WorkManager's answer is handed back, and read where the outbox is asked for`() {
        val worker = read("$main/sync/OutboundSyncWorker.kt")
        assertTrue(worker.contains("fun enqueueForConnection(context: Context, connectionId: String): Operation {"), "the asking is handed back: WorkManager says in it, and only in it, whether the request was taken")
        assertTrue(
            worker.contains(
                "        suspend fun carryOutbox(context: Context, connectionId: String): Boolean =\n" +
                    "            carried({ enqueueForConnection(context, connectionId) }) { err ->\n" +
                    "                Log.w(TAG, \"the outbox could not be handed to WorkManager\", err)\n" +
                    "            }\n",
            ),
            "and read for the caller through `carried`, which a unit test can reach: an asking that could not be made is said of in the log, and not left as taken",
        )
    }

    @Test
    fun `no place asks WorkManager for the outbox without reading the answer`() {
        assertEquals(
            emptyList<String>(),
            linesSaying("OutboundSyncWorker.enqueueForConnection("),
            "the asking on its own is nobody's to make outside the worker: every caller reads whether WorkManager took it",
        )
        assertEquals(
            listOf(
                "HealthWorker.kt: WorkManager.getInstance(context).enqueueUniqueWork(\"release_health\", ExistingWorkPolicy.APPEND_OR_REPLACE, work)",
                "OutboundSyncWorker.kt: return WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(",
            ),
            linesSaying("enqueueUniqueWork("),
            "only the outbox and the separate diagnostics queue enqueue unique work",
        )
        assertEquals(
            mapOf("ShareReceiverActivity.kt" to 2, "ConversationAndBoardSection.kt" to 1, "NotificationQuickActions.kt" to 1),
            linesSaying("OutboundSyncWorker.carryOutbox(").groupingBy { it.substringBefore(":") }.eachCount(),
            "the share's send and its asking again, the conversation's one asking that its five places go by, and the notification's allow-once",
        )
    }

    @Test
    fun `the conversation asks for the outbox by one rule, which says whether the notice stands`() {
        val section = read("$main/ui/ConversationAndBoardSection.kt")
        assertTrue(
            section.contains("    var outboxNotCarried by remember(connectionId, selectedConversationId) { mutableStateOf(false) }\n"),
            "kept for as long as what is said of the last send is: it is of the same send",
        )
        assertTrue(
            section.contains(
                "    suspend fun carryOutboxNow(somethingToCarry: Boolean) {\n" +
                    "        outboxNotCarried = outboxNotCarriedAfter(OutboundSyncWorker.carryOutbox(context, connectionId), somethingToCarry, outboxNotCarried)\n" +
                    "    }\n",
            ),
            "every asking of the outbox goes by one rule: taken, the notice goes; not taken, with something to carry, it stands; not taken, with nothing, as it stood",
        )
        assertTrue(
            section.contains(
                "                            if (startsInMainConversation && err is ConversationCreationUndelivered &&\n" +
                    "                                lightManagementCoordinator.hasAutomaticallyRetriableConversationDrafts()\n" +
                    "                            ) carryOutboxNow(somethingToCarry = true)\n",
            ),
            "a conversation that could not be opened and was kept: asked for only where there is a draft to carry — and said of nowhere else",
        )
        assertEquals(
            2,
            times(section, "                        if (coordinator.hasAutomaticallyRetriablePrompts()) carryOutboxNow(somethingToCarry = true)\n"),
            "a message sent, and a prompt waiting that was answered again: asked for only where something is left that goes by itself",
        )
        assertTrue(
            section.contains("                            carryOutboxNow(somethingToCarry = true)\n                            feedback = err.failureText(context)\n"),
            "a card's action that did not go: the action is in the outbox, and the notice stands unless WorkManager takes the asking",
        )
        assertTrue(
            section.contains(
                "                        carryOutboxNow(somethingToCarry = coordinator.hasAutomaticallyRetriablePrompts())\n" +
                    "                        messages = coordinator.readCachedMessages(selectedConversationId)\n",
            ),
            "a message whose sending stopped: nothing is said to be saved where nothing was — only where a prompt is left that goes by itself",
        )
    }

    @Test
    fun `the conversation's page says it where the outbox was not taken, asks again on the person's word, and takes it down once a sync sent it all`() {
        val section = read("$main/ui/ConversationAndBoardSection.kt")
        assertTrue(
            section.contains("    val carryOutbox: () -> Unit = {\n        scope.launch { carryOutboxNow(somethingToCarry = true) }\n    }\n"),
            "asked for again on the person's word, and said no more once WorkManager has taken it",
        )
        assertEquals(2, times(section, "outboxNotCarried = outboxNotCarried, onCarryOutbox = carryOutbox,"), "given to the page a conversation is on, and to the directory")
        val directory = between(section, "internal fun ConversationDirectoryScreen(", "        ConversationLoadStatus(load, onRefresh)\n")
        assertTrue(directory.contains("        if (outboxNotCarried) OutboxNotCarriedNotice(onCarryOutbox)\n"), "said in the directory, under what is said of the last send")
        val conversation = between(section, "internal fun ImmersiveStreamingConversationScreen(", "        if (!showingOfflineHistory) ConversationLoadStatus(load, onRetry)\n")
        assertTrue(
            conversation.contains("        if (outboxNotCarried) OutboxNotCarriedNotice(onCarryOutbox, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))\n"),
            "and on the page of a conversation",
        )
        assertTrue(
            section.contains(
                "                coordinator.syncDurableChanges()\n" +
                    "                // The outbox is sent straight from here, so what the notice was said of is gone — unless\n" +
                    "                // a prompt, a draft or a card's action is still waiting there (`INV-2964`).\n" +
                    "                outboxNotCarried = outboxNotCarried &&\n" +
                    "                    (coordinator.hasAutomaticallyRetriablePrompts() || lightManagementCoordinator?.hasAutomaticallyRetriableConversationDrafts() == true ||\n" +
                    "                        coordinator.hasQueuedCardActions())\n" +
                    "                conversations = coordinator.refreshConversations(requireConnection = true)\n",
            ),
            "a sync that sends the outbox straight from the page takes the notice down, unless a prompt, a draft or a card's action is still waiting there",
        )
    }

    @Test
    fun `the share's send says the outbox carried only where WorkManager took the asking`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(
            receiver.contains(
                "        val carried = !waiting || OutboundSyncWorker.carryOutbox(context.applicationContext, connectionId)\n" +
                    "        ShareSent(waiting = waiting, connectionId = connectionId, carried = carried)\n",
            ),
            "one that waits for a connection is said as carried only once WorkManager has taken the asking",
        )
        assertTrue(
            receiver.contains("        onCarryAgain = { connectionId -> OutboundSyncWorker.carryOutbox(context.applicationContext, connectionId) },\n"),
            "and asked for again on the person's word",
        )
    }

    @Test
    fun `allow-once from a notification is said as going only where WorkManager took the asking`() {
        val actions = read("$main/NotificationQuickActions.kt")
        assertTrue(actions.contains("        setOutboxGoing: suspend (String) -> Boolean,\n"), "what makes the outbox go answers whether WorkManager took the asking")
        assertTrue(
            actions.contains("        if (!delivered && !setOutboxGoing(action.connectionId)) return Outcome.SAVED_NOT_CARRIED\n"),
            "in the outbox with nothing set to carry it is said as that, not as allowed and going",
        )
        assertTrue(actions.contains("            OutboundSyncWorker.carryOutbox(app, connectionId)\n"), "and it is WorkManager's own answer that is read")
        val receiver = read("$main/NotificationActionReceiver.kt")
        assertTrue(
            receiver.contains(
                "                    NotificationQuickActions.Outcome.SAVED_NOT_CARRIED -> {\n" +
                    "                        LumenBoxMessagingBridge.cancelNotification(context, notice)\n" +
                    "                        withContext(Dispatchers.Main) {\n" +
                    "                            Toast.makeText(context, context.getString(R.string.notification_decision_not_carried), Toast.LENGTH_LONG).show()\n" +
                    "                        }\n" +
                    "                    }\n",
            ),
            "the notice goes — a second tap has nothing left to answer — and what stands is said, since the notice cannot say it",
        )
    }
}
