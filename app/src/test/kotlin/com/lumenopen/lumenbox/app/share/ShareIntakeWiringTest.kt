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
        assertTrue(sheet.contains("lockCredential.ask()"))
        assertTrue(sheet.contains("if (unlocked && stage === ShareStage.Looking)"), "nothing is read while it is locked")
        assertTrue(sheet.contains("locked = !unlocked"), "and the sheet stays locked until the credential is given")
        assertTrue(sheet.contains("MeAppLockController(applicationContext).lockEnabled"), "the sheet is locked when the app is")
    }

    @Test
    fun `the diagnostics share does not offer this app's own sheet`() {
        val diagnostics = read("$main/ui/MeDiagnostics.kt")
        assertTrue(diagnostics.contains("Intent.EXTRA_EXCLUDE_COMPONENTS"))
        assertTrue(diagnostics.contains("ShareReceiverActivity::class.java"))
    }
}
