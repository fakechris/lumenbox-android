package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.CameraQrPairingScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CameraOrganisationConfirmationOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun discoveryConfirmationContinuesDirectlyAfterItsSingleConfirmation() {
        val serverUrl = "https://org.example.test"
        val legacyOffers = mutableListOf<String>()
        val confirmedOffers = mutableListOf<String>()
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                CameraQrPairingScreen(
                    initialPairingUri = "lumenbox://org#server=https%3A%2F%2Forg.example.test",
                    isBusy = false,
                    externalError = null,
                    onPairRequested = { _, _, _ -> },
                    onOrganisationOffer = { legacyOffers.add(it) },
                    onOrganisationConfirmed = { confirmedOffers.add(it) },
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(serverUrl).assertIsDisplayed()
        composeRule.onNodeWithTag("organisation-discovery-continue").performClick()
        composeRule.waitForIdle()

        assertTrue(legacyOffers.isEmpty())
        assertEquals(listOf(serverUrl), confirmedOffers)
    }

    @Test
    fun legacyCameraOfferStillRequestsDestinationConfirmation() {
        val serverUrl = "https://org.example.test"
        val legacyOffers = mutableListOf<String>()
        val confirmedOffers = mutableListOf<String>()
        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                CameraQrPairingScreen(
                    initialPairingUri = "lumenbox://pair#server=https%3A%2F%2Forg.example.test&code=PAIR-123",
                    isBusy = false,
                    externalError = null,
                    onPairRequested = { _, _, _ -> },
                    onOrganisationOffer = { legacyOffers.add(it) },
                    onOrganisationConfirmed = { confirmedOffers.add(it) },
                    onCancel = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(listOf(serverUrl), legacyOffers)
        assertTrue(confirmedOffers.isEmpty())
    }
}
