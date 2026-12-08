package com.lumenopen.lumenbox.conversation

import kotlinx.serialization.Serializable

/**
 * Operations the server has promised and not built yet (INV-2264, the v1.1 slice): starting a
 * conversation from the phone, the template and slash-skill catalogues, and routine management.
 *
 * They are **not in the vendored contract package** (`contracts/lumenbox-contract`), so nothing here
 * is generated from it: these are the shapes the server's plan describes, kept by the app so the
 * screens are ready, and every call is ready for the server to answer `404 api-not-found` until the
 * operations land. When they do, this file goes: the package will name them, and the generated models
 * replace these as they did the others.
 */
object PlannedOperations {
    const val CREATE_CONVERSATION = "/api/v1/conversations"
    const val TEMPLATES = "/api/v1/templates"
    const val SKILLS = "/api/v1/skills"
    const val ROUTINES = "/api/v1/routines"
}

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
    val muted: Boolean? = null,
    val nextRunAt: String? = null,
    val lastRunAt: String? = null,
    val lastStatus: String? = null,
    val spendGuardPaused: Boolean? = null,
    val spendGuardReason: String? = null,
)

@Serializable
data class PlannedPatchRoutineRequest(
    val enabled: Boolean? = null,
    val muted: Boolean? = null,
    val schedule: String? = null,
)
