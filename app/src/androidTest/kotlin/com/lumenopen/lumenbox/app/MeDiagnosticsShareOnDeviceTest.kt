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
 * send intent wrapped inside.
 */
@RunWith(AndroidJUnit4::class)
class MeDiagnosticsShareOnDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION")
    private fun Intent.leftOut(): List<ComponentName>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableArrayListExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ComponentName::class.java)
        } else {
            getParcelableArrayListExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)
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

            // Where the ask stood before, to no effect: the chooser is not given what the send intent carries.
            val asBefore = Intent.createChooser(Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayListOf(own)) }, null)
            assertNull("the chooser does not take it over", asBefore.leftOut())
        } finally {
            file.delete()
        }
    }
}
