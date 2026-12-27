package com.lumenopen.lumenbox.conversation

import com.lumenopen.lumenbox.generated.models.Conversation
import com.lumenopen.lumenbox.generated.models.MessageSent
import kotlinx.serialization.Serializable

/**
 * Light-management routes outside the vendored contract package (INV-2264). The released
 * start operation sends to an agent's main conversation; the draft create capability has a
 * different request and is only used by a server that advertises it.
 */
object PlannedOperations {
    const val CREATE_CONVERSATION = "/api/v1/conversations"
    const val TEMPLATES = "/api/v1/templates"
    const val SKILLS = "/api/v1/skills"
    const val ROUTINES = "/api/v1/routines"
}

@Serializable
internal data class StartConversationRequest(
    val clientMessageId: String,
    val agentId: String,
    val text: String,
)

@Serializable
internal data class StartConversationResponse(
    val conversation: Conversation,
    val sent: MessageSent,
)

@Serializable
data class PlannedCreateConversationRequest(
    val clientConversationKey: String,
    val title: String,
    val agentId: String,
    val participantAgentIds: List<String>? = null,
    val templateId: String? = null,
    val initialText: String? = null,
    val attachmentIds: List<String>? = null,
)

@Serializable
data class PlannedCreateConversationResponse(
    val conversation: PlannedConversationSummary,
    val initialMessage: PlannedConversationMessage? = null,
)

@Serializable
data class PlannedConversationSummary(
    val id: String,
    val title: String,
    val agentId: String,
    val agentName: String? = null,
    val participantAgentIds: List<String>? = null,
    val updatedAt: String? = null,
    val running: Boolean? = null,
)

@Serializable
data class PlannedConversationMessage(
    val id: String,
    val conversationId: String,
    val clientMessageId: String? = null,
    /** `user` or `assistant`, as the plan names them. */
    val role: String? = null,
    val text: String,
    val createdAt: String? = null,
)

@Serializable
data class PlannedTemplatePage(
    val items: List<PlannedStarterTemplate> = emptyList(),
)

@Serializable
data class PlannedStarterTemplate(
    val id: String,
    val title: String,
    val summary: String? = null,
    val promptTemplate: String,
    val recommendedAgentId: String? = null,
    val category: String? = null,
)

@Serializable
data class PlannedSkillPage(
    val items: List<PlannedSlashSkillSummary> = emptyList(),
)

@Serializable
data class PlannedSlashSkillSummary(
    val name: String,
    val summary: String? = null,
    val argumentHint: String? = null,
    val slug: String? = null,
    val description: String? = null,
    val useText: String? = null,
)

@Serializable
data class PlannedRoutinePage(
    val items: List<PlannedRoutineSummary> = emptyList(),
)

@Serializable
data class PlannedRoutineSummary(
    val id: String,
    val name: String,
    val agentId: String? = null,
    val agentName: String? = null,
    val schedule: String,
    val enabled: Boolean,
    val hold: RoutineHold? = null,
    val nextRunAt: String? = null,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val spendGuardPaused: Boolean? = null,
    val spendGuardReason: String? = null,
)

@Serializable
data class PlannedPatchRoutineRequest(val enabled: Boolean)

@Serializable
data class RoutineHold(val reason: String, val at: String? = null)
