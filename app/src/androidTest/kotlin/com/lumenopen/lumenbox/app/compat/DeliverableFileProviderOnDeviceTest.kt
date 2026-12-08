package com.lumenopen.lumenbox.app.compat

import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DeliverableFileProviderOnDeviceTest {
    @Test
    fun deliverablesAndDiagnosticsHaveDistinctPrivateProviders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deliverableAuthority = context.packageName + ".files"
        val diagnosticsAuthority = context.packageName + ".diagnostics"
        val deliverables = requireNotNull(context.packageManager.resolveContentProvider(deliverableAuthority, 0))
        val diagnostics = requireNotNull(context.packageManager.resolveContentProvider(diagnosticsAuthority, 0))
        assertNotEquals(diagnostics.name, deliverables.name)
        assertFalse(deliverables.exported)
        assertTrue(deliverables.grantUriPermissions)

        val folder = File(context.cacheDir, "deliverables").apply { mkdirs() }
        val file = File.createTempFile("preview-", ".txt", folder)
        try {
            val expected = "plain text"
            file.writeText(expected)
            val uri = FileProvider.getUriForFile(context, deliverableAuthority, file)
            assertEquals("text/plain", context.contentResolver.getType(uri))
            assertEquals(expected, context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
        } finally {
            file.delete()
        }
    }
}
