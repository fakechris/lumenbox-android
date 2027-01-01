package com.lumenopen.lumenbox.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lumenopen.lumenbox.app.ui.ConversationComposerAttachmentDrafts
import com.lumenopen.lumenbox.app.ui.conversationComposerSaveableStateKey
import com.lumenopen.lumenbox.conversation.LocalUploadAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationComposerDraftOnDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun wordsAreCountedAfterTheActivityIsMadeAgainAndFilesAreNot() {
        val saved = hashSetOf<String>()
        ConversationComposerAttachmentDrafts("installation-a", saved).run {
            keep("words", words = true, files = false)
            keep("files", words = false, files = true)
            keep("both", words = true, files = true)
            assertEquals(3, count)
            keep("both", words = true, files = false)
            assertEquals(3, count)
        }
        val again = ConversationComposerAttachmentDrafts("installation-a", saved)
        assertEquals("the files went with the activity", 2, again.count)
        again.keep("words", words = false, files = false)
        assertEquals(1, again.count)
    }

    @Test
    fun questionShortcutRetainsDraftAndAttachmentsWithoutCrossConversationLeak() {
        val attachmentDrafts = ConversationComposerAttachmentDrafts("installation-a")
        val showingMessages = mutableStateOf(true)
        val conversationId = mutableStateOf("conversation-a")
        val attachments = mapOf(
            "conversation-a" to LocalUploadAttachment("a", "a.txt", "text/plain", bytes = byteArrayOf(1)),
            "conversation-b" to LocalUploadAttachment("b", "b.txt", "text/plain", bytes = byteArrayOf(2)),
        )

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                val stateHolder = rememberSaveableStateHolder()
                if (showingMessages.value) {
                    val currentConversationId = conversationId.value
                    stateHolder.SaveableStateProvider(
                        conversationComposerSaveableStateKey("installation-a", currentConversationId),
                    ) {
                        var draft by rememberSaveable(currentConversationId) { mutableStateOf("") }
                        var stagedAttachments by remember(currentConversationId) {
                            attachmentDrafts.forConversation(currentConversationId)
                        }
                        Column {
                            OutlinedTextField(
                                value = draft,
                                onValueChange = { draft = it },
                                modifier = Modifier.testTag("composer-draft"),
                            )
                            Text(
                                stagedAttachments.joinToString { it.fileName },
                                modifier = Modifier.testTag("staged-attachments"),
                            )
                            Button(onClick = { stagedAttachments = listOfNotNull(attachments[currentConversationId]) }) {
                                Text("Stage attachment")
                            }
                            Button(onClick = { showingMessages.value = false }) { Text("Answer shortcut") }
                            Button(onClick = { conversationId.value = "conversation-b" }) { Text("Switch conversation") }
                        }
                    }
                } else {
                    Button(onClick = { showingMessages.value = true }) { Text("Messages") }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("composer-draft").performTextInput("Draft A")
        composeRule.onNodeWithText("Stage attachment").performClick()
        composeRule.onNodeWithText("Answer shortcut").performClick()
        composeRule.onNodeWithText("Messages").performClick()
        composeRule.onNodeWithTag("composer-draft").assertTextEquals("Draft A")
        composeRule.onNodeWithTag("staged-attachments").assertTextEquals("a.txt")

        composeRule.onNodeWithText("Switch conversation").performClick()
        composeRule.onNodeWithTag("composer-draft").assertTextEquals("")
        composeRule.onNodeWithTag("staged-attachments").assertTextEquals("")
    }

    @Test
    fun deliverableReentryDoesNotRestoreAnotherConversationDraft() {
        val attachmentDrafts = ConversationComposerAttachmentDrafts("installation-a")
        val activeDestination = mutableStateOf("messages")
        val selectedConversationId = mutableStateOf<String?>("conversation-a")
        val attachments = mapOf(
            "conversation-a" to LocalUploadAttachment("a", "a.txt", "text/plain", bytes = byteArrayOf(1)),
            "conversation-b" to LocalUploadAttachment("b", "b.txt", "text/plain", bytes = byteArrayOf(2)),
        )

        composeRule.runOnUiThread {
            composeRule.activity.setContent {
                val stateHolder = rememberSaveableStateHolder()
                if (activeDestination.value == "messages") {
                    val currentConversationId = selectedConversationId.value
                    stateHolder.SaveableStateProvider(
                        conversationComposerSaveableStateKey("installation-a", currentConversationId),
                    ) {
                        if (currentConversationId == null) {
                            Button(onClick = { selectedConversationId.value = "conversation-b" }) {
                                Text("Open conversation B")
                            }
                        } else {
                            var draft by rememberSaveable(currentConversationId) { mutableStateOf("") }
                            var stagedAttachments by remember(currentConversationId) {
                                attachmentDrafts.forConversation(currentConversationId)
                            }
                            Column {
                                OutlinedTextField(
                                    value = draft,
                                    onValueChange = { draft = it },
                                    modifier = Modifier.testTag("composer-draft"),
                                )
                                Text(
                                    stagedAttachments.joinToString { it.fileName },
                                    modifier = Modifier.testTag("staged-attachments"),
                                )
                                Button(onClick = {
                                    stagedAttachments = listOfNotNull(attachments[currentConversationId])
                                }) {
                                    Text("Stage attachment")
                                }
                                Button(onClick = {
                                    selectedConversationId.value = null
                                    activeDestination.value = "deliverable"
                                }) {
                                    Text("Open deliverable")
                                }
                            }
                        }
                    }
                } else {
                    Button(onClick = { activeDestination.value = "messages" }) { Text("Messages") }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("composer-draft").performTextInput("Draft A")
        composeRule.onNodeWithText("Stage attachment").performClick()
        composeRule.onNodeWithText("Open deliverable").performClick()
        composeRule.onNodeWithText("Messages").performClick()
        composeRule.onNodeWithText("Open conversation B").performClick()

        composeRule.onNodeWithTag("composer-draft").assertTextEquals("")
        composeRule.onNodeWithTag("staged-attachments").assertTextEquals("")
    }

    @Test
    fun composerStateIsScopedByInstallationAndConversation() {
        val firstInstallationDrafts = ConversationComposerAttachmentDrafts("installation-a")
        val secondInstallationDrafts = ConversationComposerAttachmentDrafts("installation-b")
        firstInstallationDrafts.forConversation("conversation-a").value = listOf(
            LocalUploadAttachment("a", "a.txt", "text/plain", bytes = byteArrayOf(1)),
        )

        assertTrue(secondInstallationDrafts.forConversation("conversation-a").value.isEmpty())
        assertNotEquals(
            conversationComposerSaveableStateKey("installation-a", "conversation-a"),
            conversationComposerSaveableStateKey("installation-b", "conversation-a"),
        )
        assertNotEquals(
            conversationComposerSaveableStateKey("installation-a", "conversation-a"),
            conversationComposerSaveableStateKey("installation-a", "conversation-b"),
        )
    }
}
