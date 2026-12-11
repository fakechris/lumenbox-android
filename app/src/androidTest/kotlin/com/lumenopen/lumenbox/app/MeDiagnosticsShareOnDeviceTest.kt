package com.lumenopen.lumenbox.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.share.ShareReceiverActivity
import com.lumenopen.lumenbox.app.ui.MeDiagnostics
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The system's share panel, as the diagnostics bundle is handed to it (`INV-2763`), on a device:
 * this app's own share sheet is asked to be left out of it (`INV-2276`), and the ask stands where
 * the system reads it — on the chooser, which `Intent.createChooser` does not take over from the
 * send intent wrapped inside — and as an array: the system's chooser reads it with
 * `getParcelableArrayExtra` (`ChooserActivity`), and of a list it sees nothing.
 */
@RunWith(AndroidJUnit4::class)
class MeDiagnosticsShareOnDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** What the system's chooser reads: an array. Put as a list, nothing is read. */
    @Suppress("DEPRECATION")
    private fun Intent.leftOut(): List<ComponentName>? {
        val read: Array<*>? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
            } else {
                getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)
            }
        return read?.map { it as ComponentName }
    }

    @Suppress("DEPRECATION")
    private fun Intent.sent(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else getParcelableExtra(Intent.EXTRA_INTENT)

    @Suppress("DEPRECATION")
    private fun Intent.file(): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else getParcelableExtra(Intent.EXTRA_STREAM)

    @Test
    fun thePanelIsAskedToLeaveOutThisAppsOwnSheetAndTheAskStandsOnTheChooser() {
        val directory = File(context.cacheDir, "diagnostics").also { it.mkdirs() }
        val file = File(directory, "lumenbox-diagnostics-fixture.ndjson").also { it.writeText("fixture\n") }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
            val chooser = MeDiagnostics.shareChooser(context, uri)
            val own = ComponentName(context, ShareReceiverActivity::class.java)

            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            assertEquals("the chooser is told to leave this app's own sheet out", listOf(own), chooser.leftOut())
            val send = requireNotNull(chooser.sent())
            assertEquals("and is still offered the file", uri, send.file())
            assertNull("nothing is left on the send intent, where nothing reads it", send.leftOut())

            // Where the ask stood at first, to no effect: on the send intent, which the chooser is not given.
            val onTheSendIntent = Intent.createChooser(Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(own)) }, null)
            assertNull("the chooser does not take it over", onTheSendIntent.leftOut())

            // And how it was put at first, to no effect either: as a list. The system's chooser reads an array.
            val asAList = Intent(Intent.ACTION_CHOOSER).apply { putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayListOf(own)) }
            assertNull("of a list the system's chooser sees nothing", asAList.leftOut())
        } finally {
            file.delete()
        }
    }
}
