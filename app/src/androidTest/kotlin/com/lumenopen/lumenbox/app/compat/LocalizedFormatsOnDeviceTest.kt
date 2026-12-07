package com.lumenopen.lumenbox.app.compat

import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lumenopen.lumenbox.app.MainActivity
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.ui.AppearanceSectionCard
import com.lumenopen.lumenbox.app.ui.LocalFormats
import com.lumenopen.lumenbox.app.ui.appearanceLanguageHintRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * A moment and a size as this phone writes them, and the row that says which language this is (`INV-2764`). Runs
 * in English and in Chinese (`scripts/device-tests.sh`): what it expects follows the language the app is in.
 */
@RunWith(AndroidJUnit4::class)
class LocalizedFormatsOnDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val chinese = Locale.getDefault().language == "zh"

    @Test
    fun aDeadlineReadsAsThisPhoneWritesAMoment() {
        val then = OffsetDateTime.parse("2001-01-15T04:30:00Z").atZoneSameInstant(ZoneId.systemDefault())
        val said = LocalFormats.moment(context, then.toInstant())
        // The hour as the phone shows it: around the clock, or with the system's morning and afternoon.
        val time = "(上午|下午 ?)?(1[0-2]|\\d{1,2}):\\d{2}( ?[AP]M)?"
        val written = if (chinese) {
            Regex("${then.year}年${then.monthValue}月${then.dayOfMonth}日 ?$time")
        } else {
            Regex("${then.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} ${then.dayOfMonth}, ${then.year}, $time")
        }
        assertTrue("«$said» is not the moment $then written in ${Locale.getDefault()}", written.matches(said))
    }

    @Test
    fun aSizeReadsAsTheSystemNamesItInItsOwnSettings() {
        // Counted as the system counts, by thousands, and spelled as it spells them (`kB` with a small k) —
        // the same file shows the same size in its Files app.
        assertEquals("1.5 MB", LocalFormats.byteSize(context, 1_500_000L))
        assertEquals("820 kB", LocalFormats.byteSize(context, 820_000L))
        assertEquals("7 B", LocalFormats.byteSize(context, 7L))
    }

    @Test
    fun theLanguageRowSaysWhichLanguageThisIs() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity -> activity.setContent { AppearanceSectionCard() } }
            // The catalog names itself: each language says its own name, as the system's settings do.
            val expected = listOf(
                context.getString(R.string.appearance_title),
                context.getString(R.string.appearance_language),
                if (chinese) "简体中文" else "English",
                // The sentence depends on the system: this app's own setting, or the whole phone's.
                context.getString(appearanceLanguageHintRes()),
            )
            var said = emptyList<String>()
            val deadline = SystemClock.uptimeMillis() + 5_000
            // The window carries the activity's own title too; the card's texts are what is read in order.
            while (said != expected && SystemClock.uptimeMillis() < deadline) {
                val shown = ArrayList<String>()
                instrumentation.uiAutomation.rootInActiveWindow?.let { shown += it.texts() }
                said = shown.filter { it in expected }
                if (said != expected) SystemClock.sleep(50)
            }
            assertEquals(expected, said)
        }
    }

    /** Every text in the window, in the order a person reads them. */
    private fun AccessibilityNodeInfo.texts(): List<String> = buildList {
        text?.toString()?.let { add(it) }
        for (index in 0 until childCount) getChild(index)?.let { addAll(it.texts()) }
    }
}
