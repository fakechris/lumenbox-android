package com.lumenopen.lumenbox.app

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lumenopen.lumenbox.app.ui.DeliverableMetadataRow
import com.lumenopen.lumenbox.app.ui.InstallationReadFailure
import com.lumenopen.lumenbox.app.ui.QuietHoursEditor
import com.lumenopen.lumenbox.app.ui.QuietHoursSync
import com.lumenopen.lumenbox.app.ui.ReviewHandoff
import com.lumenopen.lumenbox.app.ui.WorkCardRow
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.contract.LumenBoxJson
import com.lumenopen.lumenbox.contract.OpenEnum
import com.lumenopen.lumenbox.conversation.DeliverableMetadata
import com.lumenopen.lumenbox.conversation.WorkItemSummary
import com.lumenopen.lumenbox.conversation.WorkStateKind
import com.lumenopen.lumenbox.generated.models.InboxItem
import com.lumenopen.lumenbox.inbox.InboxLanding
import com.lumenopen.lumenbox.push.QuietHoursPreference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class FirstReleaseHandoffsOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun reviewKeepsTheTaskOnTheWebAndOnThePhone() {
        val review = InboxDecisionItem.from(LumenBoxJson.default.decodeFromString(
            InboxItem.serializer(),
            """{"id":"r1","kind":"review","title":"Release notes","detail":"","workId":"t1","decision":true,"actions":["open-on-page"],"stepUpRequired":false}""",
        ))
        val landing = InboxLanding.of(review)
        var openedUrl: String? = null
        var openedTask: InboxLanding? = null
        compose.runOnUiThread {
            compose.activity.setContent {
                Column {
                    ReviewHandoff(review, "https://box.example", landing, {}, { openedUrl = it })
                    ReviewHandoff(review, null, landing, { openedTask = it })
                }
            }
        }
        button(R.string.inbox_review_open_web).performClick()
        assertEquals("https://box.example/?task=t1", openedUrl)
        button(R.string.inbox_review_no_web_address).assertExists()
        compose.onAllNodes(androidx.compose.ui.test.hasText(compose.activity.getString(R.string.inbox_review_open_task)))[1].performClick()
        assertEquals(InboxLanding.TaskDetail("r1", "t1", readOnly = true), openedTask)
    }

    @Test
    fun boardAndListSendTheSameOpaqueIdToThePreview() {
        val metadata = DeliverableMetadata("dl_dDEKZDE", "q3-summary.md", "text/markdown", createdAt = "2026-12-01T09:00:00Z")
        val item = WorkItemSummary(
            "t1", "Report", OpenEnum.Known(WorkStateKind.DONE, "done"),
            deliverableIds = listOf("d1"), deliverables = listOf(metadata), updatedAt = metadata.createdAt,
        )
        val opened = mutableListOf<String>()
        compose.runOnUiThread {
            compose.activity.setContent {
                Column {
                    WorkCardRow(item, null, {}, onPreviewDeliverable = { opened += it })
                    DeliverableMetadataRow(metadata, false, true) { opened += metadata.id }
                }
            }
        }
        button(R.string.board_view_deliverable).performClick()
        button(R.string.board_preview_link).performClick()
        assertEquals(listOf(metadata.id, metadata.id), opened)
    }

    @Test
    fun reviewWithoutATargetExplainsWhereToFindIt() {
        val review = InboxDecisionItem.from(LumenBoxJson.default.decodeFromString(
            InboxItem.serializer(),
            """{"id":"r2","kind":"review","title":"Release notes","detail":"","decision":false,"actions":["open-on-page"],"stepUpRequired":false}""",
        ))
        compose.runOnUiThread {
            compose.activity.setContent {
                ReviewHandoff(review, "https://box.example", InboxLanding.of(review), {})
            }
        }
        button(R.string.inbox_review_find_on_board).assertExists()
        button(R.string.inbox_review_open_web).assertDoesNotExist()
    }

    private fun button(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun quietHoursDebouncesAndRetainsTheSettingForRetry() {
        var saved: QuietHoursPreference? = null
        var syncs = 0
        compose.runOnUiThread {
            compose.activity.setContent {
                val scope = rememberCoroutineScope()
                val scheduler = remember(scope) { QuietHoursSync(scope) }
                Column {
                    QuietHoursEditor("office", null, scheduler, saveLocal = { saved = it }, sync = { ++syncs > 1 })
                }
            }
        }
        val toggle = compose.onNodeWithTag("quiet-hours-switch")
        toggle.performClick()
        toggle.performClick()
        toggle.performClick()
        compose.waitUntil(timeoutMillis = 5_000) { syncs == 1 }
        button(R.string.push_quiet_failed).assertExists()
        button(R.string.organisation_discovery_retry).performClick()
        button(R.string.push_quiet_saved).assertExists()
        assertEquals(2, syncs)
        assertEquals("22:00", saved?.startLocalTime)
    }

    @Test
    fun quietHoursAreKeptAndSyncedWhenLeavingBeforeSync() {
        val showEditor = mutableStateOf(true)
        var saved: QuietHoursPreference? = null
        val synced = mutableStateOf<QuietHoursPreference?>(null)
        compose.runOnUiThread {
            compose.activity.setContent {
                val scope = rememberCoroutineScope()
                val scheduler = remember(scope) { QuietHoursSync(scope) }
                if (showEditor.value) QuietHoursEditor(
                    "office",
                    saved,
                    scheduler,
                    saveLocal = {
                        saved = it
                        showEditor.value = false
                    },
                    sync = {
                        synced.value = saved
                        true
                    },
                )
            }
        }
        compose.onNodeWithTag("quiet-hours-switch").performClick()
        compose.onNodeWithTag("quiet-hours-switch").assertDoesNotExist()
        assertEquals("22:00", saved?.startLocalTime)
        compose.waitUntil(timeoutMillis = 5_000) { synced.value == saved }
    }

    @Test
    fun aFailedInstallationReadOffersARetryThatClearsItsError() {
        val failed = mutableStateOf(true)
        val message = compose.activity.getString(R.string.shell_other_inboxes_failed, "Office")
        compose.runOnUiThread {
            compose.activity.setContent {
                if (failed.value) InstallationReadFailure(message) { failed.value = false }
            }
        }
        compose.onNodeWithText(message).assertExists()
        button(R.string.organisation_discovery_retry).performClick()
        compose.onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun wakeFallbackCopyComesFromTheRequestedLanguage() {
        val activity = compose.activity
        val zhContext = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            setLocale(Locale.SIMPLIFIED_CHINESE)
        })
        val enContext = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            setLocale(Locale.US)
        })
        compose.runOnUiThread {
            activity.setContent {
                Text(wakeFallbackBody(zhContext))
            }
        }
        compose.onNodeWithText("有一项需要你处理").assertExists()
        compose.onNodeWithText(wakeFallbackBody(enContext)).assertDoesNotExist()
    }
}
