package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lumenopen.lumenbox.app.ui.InstallationReadFailure
import com.lumenopen.lumenbox.app.ui.OfflineInstallationRemoval
import com.lumenopen.lumenbox.storage.InstallationConnection
import com.lumenopen.lumenbox.storage.NeedsYouProjection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class OfflineInstallationRemovalOnDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun aBrokenStoreDoesNotPreventOrganisationSignOut() {
        assertRemoval(InstallationConnection.Kind.ORGANISATION, R.string.me_leave_org, R.string.me_leave_org_yes)
    }

    @Test
    fun aBrokenStoreDoesNotPreventDisconnectingAMac() {
        assertRemoval(InstallationConnection.Kind.PERSONAL_MAC, R.string.me_leave_mac, R.string.me_leave_mac_yes)
    }

    private fun assertRemoval(kind: InstallationConnection.Kind, action: Int, confirm: Int) {
        var removals = 0
        val installation = NeedsYouProjection("broken", "Broken", kind, 0)
        val activity = compose.activity
        compose.runOnUiThread {
            activity.setContent {
                InstallationReadFailure(
                    activity.getString(R.string.shell_offline_store_failed, installation.displayName),
                    recoveryAction = { OfflineInstallationRemoval(installation) { removals++ } },
                    onRetry = {},
                )
            }
        }
        val remove = compose.onNodeWithTag("offline-installation-remove")
        remove.assertTextEquals(activity.getString(action, "Broken")).performClick()
        assertEquals(0, removals)
        compose.onNodeWithText(activity.getString(R.string.pairing_cancel)).performClick()
        assertEquals(0, removals)
        remove.performClick()
        compose.onNodeWithTag("leave-account-confirm").assertTextEquals(activity.getString(confirm)).performClick()
        assertEquals(1, removals)
    }
}
