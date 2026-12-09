package com.lumenopen.lumenbox.app.ui

import com.lumenopen.lumenbox.app.i18n.RepoRoot
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.io.path.readLines

/**
 * The read-only desktop screen says a failure in its own words only (`INV-2585`): what the server
 * answered, what the stream threw, and the raw cause a watch keeps in `detail` go to the log, never
 * into a string the screen shows. Read off the source, since nothing here can be shown a screen —
 * so a line that only logs is left alone.
 */
class DesktopScreenRawTextTest {
    private val screen = RepoRoot.path
        .resolve("app/src/main/kotlin/com/lumenopen/lumenbox/app/ui/ReadOnlyDesktopVncSection.kt")
        .readLines()
        .filterNot { it.trimStart().startsWith("Log.") }

    @Test
    fun `the desktop screen shows no raw cause`() {
        for (line in screen) {
            for (raw in listOf("err.envelope.code}", "err.envelope.error}", "st.detail", ".message", ".localizedMessage")) {
                assertFalse(line.contains(raw), "the desktop screen must not show «$raw»: ${line.trim()}")
            }
        }
    }
}
