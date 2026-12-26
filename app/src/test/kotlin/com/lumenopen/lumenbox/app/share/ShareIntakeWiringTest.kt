package com.lumenopen.lumenbox.app.share

import com.lumenopen.lumenbox.app.i18n.RepoRoot
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import org.w3c.dom.NodeList

/**
 * How the share sheet is wired into the app (`INV-2276`), read off the manifest and the source.
 * What runs is tested where it lives; this is whether the pieces are joined the way the person
 * needs them to be, since none of it can be shown in a unit test.
 */
class ShareIntakeWiringTest {
    private val main = "app/src/main/kotlin/com/lumenopen/lumenbox/app"
    private val manifest: Element = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(RepoRoot.path.resolve("app/src/main/AndroidManifest.xml").toFile()).documentElement

    private fun read(path: String): String = RepoRoot.path.resolve(path).toFile().readText()

    private fun attributesOf(element: Element, name: String): String? =
        element.attributes.getNamedItem(name)?.nodeValue

    private fun NodeList.elements(): List<Element> = (0 until length).map { item(it) as Element }

    private fun children(element: Element, tag: String): List<Element> =
        (0 until element.childNodes.length).map { element.childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == tag }

    private fun <T> only(values: List<T>, what: String): T = assertEquals(1, values.size, what).let { values.single() }

    @Test
    fun `the system's share menu can hand this app one thing or several, of any type`() {
        val receiver = only(manifest.getElementsByTagName("activity").elements().filter { attributesOf(it, "android:name") == ".share.ShareReceiverActivity" }, "the receiver")
        assertEquals("true", attributesOf(receiver, "android:exported"), "any app may share to it")
        assertEquals("true", attributesOf(receiver, "android:excludeFromRecents"), "a share leaves no trace in the recent-apps list")
        assertEquals("", attributesOf(receiver, "android:taskAffinity"), "and opens in a task of its own")
        assertEquals("@style/Theme.LumenBox.ShareIntake", attributesOf(receiver, "android:theme"))

        val filters = children(receiver, "intent-filter")
        assertEquals(
            listOf("android.intent.action.SEND", "android.intent.action.SEND_MULTIPLE"),
            filters.map { only(children(it, "action"), "one action per filter").getAttribute("android:name") },
        )
        for (filter in filters) {
            assertTrue(children(filter, "category").any { it.getAttribute("android:name") == "android.intent.category.DEFAULT" })
            assertEquals("*/*", only(children(filter, "data"), "one data element per filter").getAttribute("android:mimeType"), "the type is not trusted: what a thing is, is asked of its own address")
        }
    }

    @Test
    fun `every provider of this app is one a share is refused from`() {
        val authorities = manifest.getElementsByTagName("provider").elements().mapNotNull { attributesOf(it, "android:authorities") }
        val served = authorities.map { it.removePrefix("\${applicationId}.") }.toSet()
        assertTrue(served.isNotEmpty())

        // What the reader refuses, as it is written: one suffix per provider of this app, and no fewer.
        val written = Regex("""ownProviderSuffixes = listOf\(([^)]*)\)""").find(read("$main/share/ShareIntakeReader.kt"))?.groupValues?.get(1).orEmpty()
        val refused = Regex(""""([^"]+)"""").findAll(written).map { it.groupValues[1] }.toSet()
        assertEquals(served, refused, "a provider this app serves but the share sheet does not refuse could be made to read this app's own files out")
    }

    @Test
    fun `the share sheet never opens a connection`() {
        val source = read("$main/share/ShareReceiverActivity.kt")
        val handed = Regex("""transportProvider = \{([^}]*)}""").findAll(source).map { it.groupValues[1].trim() }.toList()
        assertEquals(listOf("null", "null"), handed, "the coordinators of the share sheet are given no transport, ever")
        for (valued in listOf("transportFor", "createAuthenticatedTransport", "DirectHttpsTransport", "EncryptedRelayTransport")) {
            assertFalse(source.contains(valued), "the share sheet names $valued")
        }
    }

    @Test
    fun `the app and the share sheet ask the phone's credential the one way`() {
        val activity = read("$main/MainActivity.kt")
        assertTrue(activity.contains("LockCredentialAsker(this)"), "the app asks through the shared asker")
        assertTrue(activity.contains("lockCredential.ask()"))
        assertFalse(activity.contains("createConfirmDeviceCredentialIntent"), "Android 9's screen is started by the asker alone")

        val sheet = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(sheet.contains("LockCredentialAsker(this)"), "made as the activity is built, as a launcher must be")
        assertTrue(sheet.contains("lockCredential::ask"), "the sheet's asking is the asker's own")
        assertFalse(sheet.contains("createConfirmDeviceCredentialIntent"), "Android 9's screen is started by the asker alone here too")
    }

    /** The part of the sheet's source that is the sheet with somewhere to send. */
    private fun paneOf(sheet: String): String = between(sheet, "private fun ReadyPane(", "    SharePreview(ready.draft,")

    /** What [source] says from [from] up to [until], both of which must be written. */
    private fun between(source: String, from: String, until: String): String {
        assertTrue(source.contains(from) && source.contains(until), "both `$from` and `$until` are written")
        return source.substringAfter(from).substringBefore(until)
    }

    @Test
    fun `the lock as it stands now is taken before the sheet is covered on its return`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt").substringAfter("override fun onStart()").substringBefore("override fun onStop()")
        val taking = receiver.indexOf("appLock.refresh(applicationContext)")
        assertTrue(taking > -1, "the lock may have been switched on in the app while the sheet was away, by a controller of the app's own")
        assertTrue(taking < receiver.indexOf("appLock.onEvent(AppLockEvent.OPENED)"), "and it is taken before the sheet is covered for this return")
        assertTrue(read("$main/security/MeAppLockController.kt").contains("fun refresh(context: Context)"), "from the phone's own setting again")
    }

    @Test
    fun `the place a share goes to is taken as it is when the send is pressed, not only as it was when the sheet was made`() {
        val session = read("$main/share/ShareReceiverActivity.kt")
        val send = between(session, "suspend fun send(", "/** The coordinators work on this phone alone")
        assertTrue(send.contains("saidOthersRead = choice.seenByOtherMembers"), "what the sheet said of the place goes with the send")
        assertTrue(send.contains("isOrganisation = connection.kind == InstallationConnection.Kind.ORGANISATION"), "and what the installation is, as the sheet's list had it")
        // Where a share goes and who reads it are decided together, where the first is — from one
        // reading of the cache, so nothing is staged for a place the sheet did not say.
        val core = read("core/src/main/kotlin/com/lumenopen/lumenbox/share/ShareIntake.kt")
        val deciding = between(core, "val own = ownConversationOf(target.agentId)", "                    sendInto(own.id, message, attachments)")
        assertTrue(deciding.contains("if (!saidOthersRead && shareToAnAgentIsReadByOthers(isOrganisation, ownConversationKnown = true, opensInOwnConversation = false))"), "a conversation the phone knows of: nothing is staged for it unword")
        // And one the phone knows of none: the word is held where the opening is decided, under the
        // lock, from the one reading of the mode that picks the way.
        val opening = between(core, "openingIsAccepted = { mode ->", "                },\n            )")
        assertTrue(opening.contains("saidOthersRead || !shareToAnAgentIsReadByOthers("), "the sheet looks again, and the person sends again")
        assertTrue(core.contains("catch (_: ConversationOpeningNotAccepted) {"), "and the opening refused for it is said as that")
        assertEquals(1, Regex("""targetsOf\(store, """).findAll(session).count(), "the places are read in one place, for when the sheet is made and when it looks again")
        assertEquals(1, Regex("""places\(store\)""").findAll(session).count(), "the look goes through it")
        assertEquals(3, Regex("""placesOf\(store, """).findAll(session).count(), "as does the looking again — of the installation the share was read for")
        assertEquals(1, Regex("""= ShareTargets\.of\(""").findAll(session).count(), "from one reading")
        val said = read("$main/share/ShareIntakeSheet.kt")
        assertTrue(said.contains("is ShareSendAttempt.State.NotSent -> if (came.problem.looksAgain) onLookAgain()"), "the sheet is told to look again, in the same breath as it is told the send was not made")
        assertTrue(said.contains("this == ShareSendProblem.OTHERS_CAN_READ_NOW || this == ShareSendProblem.CANNOT_WRITE_THERE"), "of a place others can read now, and of one LumenBox may no longer write in")
        assertTrue(session.contains("stage = ShareIntakeSession.lookAgain("), "by the receiver, which reads the places again")
    }

    @Test
    fun `nothing is read while the sheet is covered`() {
        val sheet = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(sheet.contains("if (!locked && stage === ShareStage.Looking)"), "nothing is read while it is covered")
        assertTrue(sheet.contains("        locked = locked,\n"), "and the sheet is covered exactly as long as the activity says it is")
    }

    @Test
    fun `the sheet is covered as the app is covered, from the start, on leaving, and asking again on return`() {
        val receiver = between(read("$main/share/ShareReceiverActivity.kt"), "class ShareReceiverActivity", "internal suspend fun unlockWith(")
        assertTrue(
            receiver.contains("private val appLock: MeAppLockController by lazy { MeAppLockController(applicationContext) }"),
            "the app's own lock, switched where the app is covered",
        )
        assertTrue(receiver.contains("locked = appLock.snapshot.covered"), "the sheet is covered exactly while the lock covers the app")
        val starting = between(receiver, "override fun onStart()", "override fun onStop()")
        assertTrue(starting.indexOf("started = true") < starting.indexOf("\n        super.onStart()"), "started is set first: an Android 9 result delivered during ON_START finds the sheet started")
        assertTrue(starting.contains("appLock.onEvent(AppLockEvent.OPENED)"), "covered on every start: the first, and each return from the background, which asks again")
        val stopping = between(receiver, "override fun onStop()", "    /**\n     * Asks the phone's credential")
        assertTrue(stopping.contains("started = false") && stopping.contains("appLock.onEvent(AppLockEvent.WENT_TO_BACKGROUND)"), "leaving covers the sheet at once")
        val asking = read("$main/share/ShareReceiverActivity.kt").substringAfter("internal suspend fun unlockWith(")
        assertTrue(asking.contains("if (!credential()) return false"), "a credential not given keeps it covered")
        assertTrue(asking.contains("if (started) appLock.unlock()"), "and only a success while the sheet is started uncovers: one that lands after it stopped uncovers nothing")
    }

    @Test
    fun `text is asked for as it may come, styled or not`() {
        val reader = read("$main/share/ShareIntakeReader.kt")
        assertTrue(reader.contains("text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()"), "styled text is no `String`: asked for as one, nothing comes back")
        assertTrue(reader.contains("subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()"), "the title likewise")
        assertFalse(reader.contains("getStringExtra(Intent.EXTRA_"), "nothing is asked for as a `String`")
    }

    @Test
    fun `the reader hands the room on to the file it opens`() {
        val reader = read("$main/share/ShareIntakeReader.kt")
        assertTrue(
            reader.contains(
                "): StreamRead = readOpenedBy(stream, limits, room, over) {\n        asked { signal -> resolver.openAssetFileDescriptor(Uri.parse(stream.uri), \"r\", signal)?.createInputStream() }",
            ),
            "the room it was told is the room the file is read within, and the address is the file's own",
        )
    }

    @Test
    fun `files are read one after the other, each within the room the share has left`() {
        val looking = between(read("$main/share/ShareReceiverActivity.kt"), "val draft = ShareIntake.assemble(", "        ShareStage.Ready(")
        assertTrue(looking.contains("ShareIntake.readWithin(plan, limits) { stream, room, over ->"), "not all of them before any is left out")
        assertTrue(looking.contains("ShareIntakeReader.read(resolver, stream, limits, room, over)"), "and the reader is told the room")
    }

    /** The sheet's own part: from where it is made to where it is chosen between its panes. */
    private fun sheetOf(sheet: String): String = between(sheet, "internal fun ShareIntakeSheet(", "            when {\n                locked -> LockedPane(onUnlock)")

    @Test
    fun `what was picked and written is kept over the sheet's being made again`() {
        val sheet = read("$main/share/ShareIntakeSheet.kt")
        assertTrue(sheetOf(sheet).contains("var kept by rememberSaveable(stateSaver = shareIntakeFormSaver)"), "kept by what the system keeps")
        assertTrue(sheetOf(sheet).contains("val attempt = shareSendAttempt(context)"), "and the send is the activity's, kept over the sheet's being made again too")
        assertTrue(paneOf(sheet).contains("val form = kept?.withChoicesFrom(ready.targets) ?: ShareIntakeForm()"), "the place picked is taken from the places as they are then")
    }

    @Test
    fun `what was picked, and a send that is going, are the sheet's and not the pane's, so that covering the sheet takes neither away`() {
        val sheet = read("$main/share/ShareIntakeSheet.kt")
        val mine = sheetOf(sheet)
        val pane = between(sheet, "private fun ReadyPane(", "/** How many of the things left out")

        // The pane with somewhere to send is gone while the app lock covers the sheet, and is made
        // anew when the sheet is uncovered: nothing it keeps alone would come back.
        assertTrue(mine.contains("val cameOfIt = attempt.state"), "what came of the send — going, or not sent and why — is kept by the attempt, which outlives the pane too")
        assertFalse(pane.contains("rememberSaveable"), "nothing the covering could take away is kept in the pane")
        assertFalse(pane.contains("rememberCoroutineScope"), "and the send does not run in a scope the pane takes with it as it goes")
        assertTrue(
            pane.contains("enabled = form.canSend(ready.draft.isEmpty) && !sending && !notCarried"),
            "a send is not started under one that is going — not in a pane made anew either — nor over one that went and whose outbox was not taken",
        )
        assertTrue(
            sheet.contains(
                "stage is ShareStage.Ready -> ReadyPane(stage, kept, allOfWhatWasLeftOut, cameOfIt == ShareSendAttempt.State.Sending, (cameOfIt as? ShareSendAttempt.State.NotSent)?.problem, onKept = { kept = it }, onProblem = { attempt.seen() }, onAllOfWhatWasLeftOut = { allOfWhatWasLeftOut = it }, notCarried = (cameOfIt as? ShareSendAttempt.State.Went)?.carried == false, onCarryAgain = { attempt.carryAgain(onCarryAgain) })",
            ),
            "the pane is given all of it, as it is when it comes back",
        )
    }

    @Test
    fun `a send is one step to its end, kept by the activity, and a sheet made again under it shows what comes of it`() {
        val attempt = read("$main/share/ShareSendAttempt.kt")
        assertTrue(attempt.contains("class ShareSendAttempt(application: Application) : AndroidViewModel(application)"), "kept by the activity: it outlives the sheet's being made again")
        assertTrue(
            attempt.contains("        if (state == State.Sending || state is State.Went) return\n        importing()\n        state = State.Sending\n        viewModelScope.launch {"),
            "no second send while one is going, nor after one went — and under way, on the main thread the sheet is drawn on, before anything is asked of the send",
        )
        assertTrue(attempt.contains("            val came = withContext(NonCancellable) {\n"), "which goes to its end though every sheet goes away under it")
        assertTrue(
            attempt.contains("                    val sent = send()\n                    if (!sent.waiting) finish(End.SUCCESS)\n                    State.Went(waiting = sent.waiting, place = place, connectionId = sent.connectionId, carried = sent.carried)\n"),
            "the share's text with the note under it, and where it goes — and, for the outbox, whether WorkManager took the asking to carry it",
        )
        assertTrue(attempt.contains("state = if (sheetsUp.get() == 0) saidOutLoud(came) else came"), "what comes of it is kept for a sheet that is up to show it in, and said out loud with none")
        assertTrue(attempt.contains("Toast.makeText(context, said, Toast.LENGTH_LONG).show()"), "said out loud once there is no sheet to show it in")

        val sheet = read("$main/share/ShareIntakeSheet.kt")
        val mine = sheetOf(sheet)
        assertTrue(mine.contains("        attempt.sheetUp()\n        onDispose { attempt.sheetGone() }\n"), "and the sheet says of itself whether it is there to show in")
        assertTrue(mine.contains(").show()\n                }\n                onDone()"), "it says how it went before it leaves — and only if that was not said out loud already")
        assertTrue(mine.contains("                if (!came.saidOutLoud) {\n"), "and said here only if the attempt did not say it out loud already: once, not twice")
        assertTrue(
            mine.contains("            ShareSendAttempt.State.Idle, ShareSendAttempt.State.Sending -> Unit\n"),
            "and nothing is done over a send that is only going: the sheet stays until it says how it went",
        )
        assertFalse(mine.contains("sendStarted"), "the sheet no longer closes over a send that the sheet there was before started")
    }

    @Test
    fun `a send saved whose outbox WorkManager would not carry is not closed over`() {
        val sheet = read("$main/share/ShareIntakeSheet.kt")
        val mine = sheetOf(sheet)
        assertTrue(
            mine.contains("    onSend: suspend (ShareChoice, String) -> ShareSent,\n    onCarryAgain: suspend (String) -> Boolean,\n"),
            "the send says whether WorkManager took the asking to carry the outbox, and the sheet has the asking again",
        )
        assertTrue(
            between(mine, "is ShareSendAttempt.State.Went -> {", "                if (!came.saidOutLoud) {\n").contains("                if (!came.carried) return@LaunchedEffect\n"),
            "not carried, the sheet is not told to close over it — before anything is said of where it went: it stays",
        )
        assertTrue(
            between(sheet, "private fun ReadyPane(", "/** How many of the things left out").contains("    if (notCarried) OutboxNotCarriedNotice(onCarryAgain)\n"),
            "and says so where it stands, with the asking again",
        )

        val attempt = read("$main/share/ShareSendAttempt.kt")
        assertTrue(attempt.contains("        if (went.carried || askingAgain) return\n"), "asked again only where WorkManager did not take the asking, and once at a time")
        assertTrue(
            attempt.contains(
                "            if (taken) {\n" +
                    "                val came = State.Went(went.waiting, went.place, went.connectionId, carried = true)\n" +
                    "                state = if (sheetsUp.get() == 0) saidOutLoud(came) else came\n" +
                    "            }\n",
            ),
            "taken, it is as any other send that went: said — out loud, with no sheet up — and closed over",
        )
        assertTrue(
            attempt.contains("is State.Went -> State.Went(came.waiting, came.place, came.connectionId, came.carried, saidOutLoud = true)"),
            "and said out loud does not make it carried: a sheet made after the saying still finds the outbox not taken",
        )
    }

    @Test
    fun `a reading that is held is let off when it is no longer wanted`() {
        val reader = read("$main/share/ShareIntakeReader.kt")
        assertTrue(
            reader.contains("            } finally {\n                runCatching { input.close() }\n"),
            "the stream is closed as the reading is given up: a read that is held ends there",
        )
        assertTrue(
            reader.contains("readOpened(stream, limits, input, room, over) { coroutineContext.ensureActive() }"),
            "and between one read and the next the reading is asked whether it is still wanted",
        )
    }

    @Test
    fun `a place that changed is looked at again once there is a sheet with somewhere to send to`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(
            receiver.contains("            lookAgainWhenReady = true\n"),
            "told of it while the share is still being read — made again under its send — the receiver keeps it until it can be acted on",
        )
        assertTrue(
            receiver.contains("    LaunchedEffect(stage, lookAgainWhenReady, locked) {\n"),
            "and run again each time the stage changes or the sheet is uncovered: the sheet's reaching the places is what lets the looking again go",
        )
        assertTrue(
            receiver.contains("        if (!locked && lookAgainWhenReady && ready != null) {\n"),
            "acted on only for a sheet that is not covered: the places name agents, which the app lock keeps off the sheet",
        )
        val read = receiver.indexOf("            stage = ShareIntakeSession.lookAgain(AppInstallationStore.get(context.applicationContext), ready)\n")
        val cleared = receiver.indexOf("            lookAgainWhenReady = false\n        }\n")
        assertTrue(
            read >= 0 && cleared > read,
            "and kept until the places are read: cleared first, the recomposition it starts could cancel the reading, " +
                "and the sheet would keep the places the send found wrong",
        )
    }

    @Test
    fun `what came of a send names the place only to a sheet that is not covered`() {
        val sheet = between(read("$main/share/ShareIntakeSheet.kt"), "is ShareSendAttempt.State.Went -> {", "                onDone()\n")
        assertTrue(sheet.contains("locked && came.waiting -> context.getString(R.string.share_queued_unnamed)"), "covered, a share that waits is said so without the name of where it goes")
        assertTrue(sheet.contains("locked -> context.getString(R.string.share_sent_unnamed)"), "and one that went likewise: the name is what the app lock keeps off the sheet, and a toast shows over whatever covers it")
        assertTrue(sheet.contains("came.waiting -> context.getString(R.string.share_queued, came.place)"), "to a sheet that is not covered, the name is said")
        val attempt = read("$main/share/ShareSendAttempt.kt")
        assertTrue(
            attempt.contains(
                "                when {\n" +
                    "                    !came.carried -> R.string.outbox_not_carried_said\n" +
                    "                    came.waiting -> R.string.share_queued_unnamed\n" +
                    "                    else -> R.string.share_sent_unnamed\n",
            ),
            "and with no sheet up there is nobody who was unlocked for it: said without the name — and said first, where WorkManager would not carry it, " +
                "that it was saved and is not set to go",
        )
    }

    @Test
    fun `nothing of what was shared is taken out of the intent while the sheet is covered`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt")
        val creating = between(receiver, "override fun onCreate(savedInstanceState: Bundle?) {", "        setContent {")
        assertFalse(creating.contains("ShareIntakeReader.read("), "the intent's own words are not taken out as the activity is built: the sheet may be covered by the app lock")
        assertTrue(creating.contains("if (!ShareIntakeReader.isAShare(intent)) {"), "only that it is a share at all")
        val looking = between(receiver, "        if (!locked && stage === ShareStage.Looking) {", "            } catch (err: CancellationException) {")
        assertTrue(looking.contains("val raw = share()"), "and taken out once it is not covered")
        assertTrue(
            looking.contains("            val raw = share()\n            if (raw == null) {\n                attempt.finish(End.INVALID)\n                onDone()\n"),
            "taken for a share at the door and found not to be one, the sheet closes: it does not stay looking for ever",
        )
        // A share is told by its action, and by nothing else an intent carries — not by its subject, its text, or its addresses.
        val reader = read("$main/share/ShareIntakeReader.kt")
        assertTrue(reader.contains("fun isAShare(intent: Intent?): Boolean = intent != null && intent.action in actions\n"), "the action, and only the action")
        assertTrue(reader.contains("        if (intent == null || !isAShare(intent)) return null\n"), "and what is not one is not read")
    }

    @Test
    fun `what was left out is said in short, and all of it on request`() {
        val sheet = read("$main/share/ShareIntakeSheet.kt")
        val preview = between(sheet, "private fun SharePreview(", "/** The places of one kind")
        assertTrue(
            preview.contains("ShareRejections(if (allOfWhatWasLeftOut) draft.rejections else draft.rejections.take(LEFT_OUT_SAID_AT_FIRST))"),
            "a share may hand over hundreds of things, each refused for its own reason: a few are said before the form, not all of them",
        )
        assertTrue(preview.contains("onClick = { onAllOfWhatWasLeftOut(!allOfWhatWasLeftOut) }"), "and all of them on request")
        assertTrue(preview.contains("if (draft.rejections.size > LEFT_OUT_SAID_AT_FIRST) {\n"), "and there is nothing to ask for unless some were left unsaid")
        assertTrue(
            sheet.contains("    SharePreview(ready.draft, allOfWhatWasLeftOut, onAllOfWhatWasLeftOut)\n"),
            "the pane hands both on: whether all is said, and where to ask for it",
        )
        assertTrue(
            sheetOf(sheet).contains("var allOfWhatWasLeftOut by rememberSaveable { mutableStateOf(false) }"),
            "which is kept over the sheet's being made again, and over its being covered",
        )
    }

    @Test
    fun `the sheet says who may read a share before the send, in the words the composer uses`() {
        val sheet = read("$main/share/ShareIntakeSheet.kt")
        val said = sheet.indexOf("if (form.chosen?.seenByOtherMembers == true) MainConversationAudienceNotice()")
        assertTrue(said > 0, "a place where other members may read the share is said to be one")
        assertTrue(said < sheet.indexOf(".testTag(\"share-send\")"), "and said before the send")
        assertTrue(read("$main/ui/LightManagementSection.kt").contains("R.string.management_main_conversation_audience"), "the notice is the composer's own")
        // Where the sheet's places are read: of what installation, and where it opens a conversation.
        val places = between(read("$main/share/ShareReceiverActivity.kt"), "private fun targetsOf(", "\n    }\n")
        assertTrue(places.contains("startsInMainConversation = light(store, connection.id).conversationStartMode() == ConversationStartMode.SEND_TO_AGENT"))
        assertTrue(places.contains("isOrganisation = connection.kind == InstallationConnection.Kind.ORGANISATION"), "of what installation the places are, as the sheet says of who may read them")
    }

    @Test
    fun `a cache that will not be read is not said as a phone with nothing on it`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(
            receiver.contains("Log.w(TAG, \"the share could not be read\", err)\n                ShareStage.NotRead"),
            "that this phone has an installation and could not read where a share may go is not that it has none",
        )
        assertTrue(
            receiver.contains("        val there = where as? Places.There\n            ?: return@withContext if (where == Places.NotRead) ShareStage.NotRead else ShareStage.NotConnected\n"),
            "a phone with nothing on it is said that, and one whose cache will not be read is said the other",
        )
        assertTrue(receiver.contains("LaunchedEffect(locked, tries)"), "and asking again looks again")
        assertTrue(receiver.contains("stage = ShareStage.Looking\n            tries += 1"), "by the sheet's own asking, which starts the looking over")
        assertTrue(
            receiver.contains("    } catch (err: Exception) {\n        Places.NotRead\n    }\n"),
            "from one reading of the cache, which says so itself",
        )
        assertTrue(read("$main/share/ShareIntakeSheet.kt").contains("stage === ShareStage.NotRead -> NotReadPane(onRetry)"), "and the sheet says so, with the way to ask again")
        assertFalse(receiver.contains("ShareStage.NotConnected\n            }"), "nowhere to send at all is said only of a phone with nothing on it")
    }

    @Test
    fun `of what was handed over, only what may still go on is asked of what sent it`() {
        val receiver = read("$main/share/ShareReceiverActivity.kt")
        assertTrue(receiver.contains("val plan = ShareIntake.planInOrder("), "what was handed over is not all asked of at once, before anything is decided")
        val looking = between(receiver, "val plan = ShareIntake.planInOrder(", "val draft = ShareIntake.assemble(")
        assertTrue(looking.contains("describe = { ShareIntakeReader.describe(resolver, it) }"), "but one thing at a time, as core asks for it")
        assertFalse(looking.contains("raw.streams.map {"), "not of every address before anything is decided")
        // In core: refused by its address, then by how many are kept already, and only then opened
        // to be learned of — where an address leads is known by opening it.
        val core = read("core/src/main/kotlin/com/lumenopen/lumenbox/share/ShareIntake.kt")
        val inOrder = between(core, "suspend fun planInOrder(", "    /**\n     * What one thing may hold")
        val byAddress = inOrder.indexOf("is ByAddress.Refused -> steps += ShareStep.Refuse(fileName(handedOver), where.problem)")
        val pastWhatAMessageCarries = inOrder.indexOf("if (kept >= limits.maxAttachments) {")
        val asking = inOrder.indexOf("describe(handedOver)")
        assertTrue(byAddress > -1 && pastWhatAMessageCarries > byAddress && asking > pastWhatAMessageCarries, "refused by its address, then by the count, and asked last")
        assertTrue(inOrder.indexOf("currentCoroutineContext().ensureActive()").let { it > -1 && it < asking }, "and asked only while the reading is still wanted")
    }

    @Test
    fun `a reading no longer wanted asks for nothing more`() {
        val core = read("core/src/main/kotlin/com/lumenopen/lumenbox/share/ShareIntake.kt")
        val reading = between(core, "suspend fun readWithin(", "    /**\n     * Puts the share together")
        val beforeEach = reading.indexOf("currentCoroutineContext().ensureActive()")
        assertTrue(beforeEach > -1, "before each file: a sheet dismissed under the reading opens none of the rest")
        assertTrue(beforeEach < reading.indexOf("readOne(stream, room, over)"), "and before it, not after")
        val reader = read("$main/share/ShareIntakeReader.kt")
        // What sent it is asked with a signal, and is told when the reading is no longer wanted: a
        // provider holding a call open is let off, instead of the next file being asked for after it.
        for (ask in listOf(
            "resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, signal)",
            "resolver.openFileDescriptor(uri, \"r\", signal)",
            "resolver.openAssetFileDescriptor(Uri.parse(stream.uri), \"r\", signal)",
        )) {
            assertTrue(reader.contains(ask), "asked with the signal: $ask")
        }
        assertTrue(reader.contains("} finally {\n                signal.cancel()"), "a signal cancelled as the asking itself is")
        assertTrue(
            reader.contains("    } catch (err: CancellationException) {\n        throw err\n    } catch (_: Exception) {\n        null\n"),
            "and a giving up is no failure to ask: it goes as it came, and is not swallowed as a name or a path not learned",
        )
    }

    @Test
    fun `the diagnostics share does not offer this app's own sheet`() {
        val diagnostics = read("$main/ui/MeDiagnostics.kt")
        // The ask stands on the chooser the system opens, where it is read — the system does not
        // carry it over from the send intent wrapped inside. And it is read as an array of
        // components (`ChooserActivity`: `getParcelableArrayExtra`): put there as a list, it is not seen.
        // The chooser's own block comes after the send intent it wraps: that is where the ask must be.
        val onTheChooser = diagnostics.substringAfter("        null,\n    ).apply {")
        val ask = onTheChooser.trim().substringBefore('\n')
        assertTrue(
            ask.contains("putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ShareReceiverActivity::class.java)))"),
            "the chooser is told to leave this app's own sheet out, as the array the system reads",
        )
        assertFalse(ask.contains("arrayListOf("), "not as a list: the system's chooser reads an array, and of a list it sees nothing")
        assertFalse(diagnostics.substringBefore("        null,\n    ).apply {").contains("EXCLUDE_COMPONENTS"), "not on the send intent alone: nothing reads it there")
    }
}
