package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.displayCategory
import com.lumenopen.lumenbox.app.words.displayPrompt
import com.lumenopen.lumenbox.app.words.displaySummary
import com.lumenopen.lumenbox.app.words.displayTitle
import com.lumenopen.lumenbox.app.words.failureText
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.auth.OrganisationAuthException
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.conversation.ComposerLexicalTrigger
import com.lumenopen.lumenbox.conversation.ComposerLexicalTriggerKind
import com.lumenopen.lumenbox.conversation.ComposerLexicalTriggerParser
import com.lumenopen.lumenbox.conversation.ConversationSummary
import com.lumenopen.lumenbox.conversation.LightManagementCoordinator
import com.lumenopen.lumenbox.conversation.LightManagementException
import com.lumenopen.lumenbox.conversation.RoutineItemSummary
import com.lumenopen.lumenbox.conversation.SlashSkillSummary
import com.lumenopen.lumenbox.conversation.StarterTemplateSummary
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import kotlinx.coroutines.launch

/**
 * Bottom sheet for creating a single-Agent direct conversation or multi-`@Agent`
 * collaborative room (`INV-2270`), with optional starter template quick-fill.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewConversationRosterSheet(
    agents: List<AgentDesktopSummary>,
    templates: List<StarterTemplateSummary>,
    isHostReachable: Boolean,
    isSubmitting: Boolean,
    errorMessage: String?,
    // INV-2760: an agent chosen before the sheet opened (from the roster's row without a chat yet).
    preselectedAgentId: String? = null,
    startsInMainConversation: Boolean = false,
    isOrganisation: Boolean = false,
    ownBoxAgentIds: Set<String> = emptySet(),
    onDismiss: () -> Unit,
    onCreateRequested: (
        primaryAgentId: String,
        primaryAgentName: String?,
        participantAgentIds: List<String>,
        title: String?,
        templateId: String?,
        initialText: String?,
    ) -> Unit,
) {
    var selectedPrimaryId by rememberSaveable(agents.size, preselectedAgentId) {
        mutableStateOf(
            preselectedAgentId?.takeIf { wanted -> agents.any { it.id == wanted } }
                ?: agents.firstOrNull()?.id.orEmpty(),
        )
    }
    var extraParticipantIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var requestedMultiAgentMode by rememberSaveable { mutableStateOf(false) }
    val multiAgentMode = requestedMultiAgentMode && !startsInMainConversation
    var selectedTemplateId by rememberSaveable { mutableStateOf<String?>(null) }
    var customTitle by rememberSaveable { mutableStateOf("") }
    var initialPrompt by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(if (startsInMainConversation) R.string.management_send_to_agent else R.string.management_new_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(when {
                            startsInMainConversation -> R.string.management_send_to_agent_hint
                            multiAgentMode -> R.string.management_multi_hint
                            else -> R.string.management_single_hint
                        }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!startsInMainConversation) FilterChip(
                    selected = multiAgentMode,
                    onClick = {
                        requestedMultiAgentMode = !multiAgentMode
                        if (!requestedMultiAgentMode) extraParticipantIds = emptySet()
                    },
                    label = { Text(stringResource(R.string.management_multi_chip)) },
                )
            }

            errorMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (agents.isEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(stringResource(R.string.management_roster_missing), style = MaterialTheme.typography.bodyMedium)
                        OutlinedTextField(
                            value = selectedPrimaryId,
                            onValueChange = { selectedPrimaryId = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.management_agent_id_label)) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(items = agents, key = { it.id }) { agent ->
                        val isPrimary = agent.id == selectedPrimaryId
                        val isCollaborator = agent.id in extraParticipantIds
                        val selected = isPrimary || (multiAgentMode && isCollaborator)
                        Surface(
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (!multiAgentMode) {
                                        selectedPrimaryId = agent.id
                                    } else if (selectedPrimaryId.isBlank()) {
                                        selectedPrimaryId = agent.id
                                    } else if (isPrimary) {
                                        // Keep primary unless another agent is promoted
                                    } else if (isCollaborator) {
                                        extraParticipantIds = extraParticipantIds - agent.id
                                    } else {
                                        extraParticipantIds = extraParticipantIds + agent.id
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            agent.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        if (agent.hasDesktop) {
                                            Text(
                                                stringResource(R.string.management_desktop_badge),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        agent.status?.takeIf { it.isNotBlank() }?.let { st ->
                                            Text(
                                                "· $st",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (agent.id in ownBoxAgentIds) {
                                        Text(
                                            stringResource(R.string.management_agent_in_your_box),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    agent.title?.takeIf { it.isNotBlank() }?.let { role ->
                                        Text(
                                            role,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (isPrimary) {
                                    Text(
                                        stringResource(R.string.management_primary_badge),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else if (multiAgentMode && isCollaborator) {
                                    Text(
                                        stringResource(R.string.management_collab_badge),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                } else if (multiAgentMode) {
                                    TextButton(
                                        onClick = {
                                            extraParticipantIds = extraParticipantIds - agent.id
                                            selectedPrimaryId = agent.id
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    ) {
                                        Text(stringResource(R.string.management_make_primary), style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (templates.isNotEmpty()) {
                Text(stringResource(R.string.management_templates_label), style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (tpl in templates) {
                        val isChosen = selectedTemplateId == tpl.id
                        FilterChip(
                            selected = isChosen,
                            onClick = {
                                if (isChosen) {
                                    selectedTemplateId = null
                                } else {
                                    selectedTemplateId = tpl.id
                                    initialPrompt = tpl.displayPrompt(context)
                                    if (!startsInMainConversation && customTitle.isBlank()) customTitle = tpl.displayTitle(context)
                                    tpl.recommendedAgentId?.takeIf { id -> agents.any { it.id == id } }?.let {
                                        selectedPrimaryId = it
                                    }
                                }
                            },
                            label = { Text(tpl.displayTitle()) },
                        )
                    }
                }
            }

            if (!startsInMainConversation) OutlinedTextField(
                value = customTitle,
                onValueChange = { customTitle = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.management_title_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = initialPrompt,
                onValueChange = { initialPrompt = it },
                maxLines = 4,
                placeholder = {
                    Text(stringResource(if (startsInMainConversation) R.string.management_message_placeholder else R.string.management_prompt_placeholder))
                },
                modifier = Modifier.fillMaxWidth(),
            )

        }

        if (isOrganisation && startsInMainConversation) {
            MainConversationAudienceNotice(
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 8.dp),
                ownBoxAgentName = agents.firstOrNull { it.id == selectedPrimaryId && it.id in ownBoxAgentIds }?.name,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = 12.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.pairing_cancel))
            }
            Button(
                onClick = {
                    val primaryAgent = agents.firstOrNull { it.id == selectedPrimaryId }
                    val allIds = buildList {
                        add(selectedPrimaryId.trim())
                        if (multiAgentMode) addAll(extraParticipantIds)
                    }.distinct()
                    val submittedText = initialPrompt.trim().takeIf { it.isNotEmpty() }
                    if (startsInMainConversation) initialPrompt = ""
                    onCreateRequested(
                        selectedPrimaryId.trim(),
                        primaryAgent?.name,
                        allIds,
                        customTitle.trim().takeIf { it.isNotEmpty() && !startsInMainConversation },
                        selectedTemplateId.takeUnless { startsInMainConversation },
                        submittedText,
                    )
                },
                enabled = selectedPrimaryId.isNotBlank() && !isSubmitting &&
                    (!startsInMainConversation || initialPrompt.isNotBlank()),
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(when {
                    startsInMainConversation && isHostReachable -> R.string.management_send_now
                    startsInMainConversation -> R.string.management_queue_message
                    isHostReachable -> R.string.management_create_now
                    else -> R.string.management_create_offline
                }))
            }
        }
    }
}

@Composable
internal fun MainConversationAudienceNotice(modifier: Modifier = Modifier, ownBoxAgentName: String? = null) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (!ownBoxAgentName.isNullOrBlank()) {
            Text(
                stringResource(R.string.management_send_to_your_box, ownBoxAgentName),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        Text(
            stringResource(R.string.management_main_conversation_audience),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Starter template quick-fill cards shown inside an empty conversation (`INV-2270`).
 */
@Composable
fun EmptyConversationStarterTemplatesView(
    templates: List<StarterTemplateSummary>,
    onSelectTemplate: (StarterTemplateSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.management_starter_title), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.management_starter_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (tpl in templates) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectTemplate(tpl) },
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                ),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tpl.displayTitle(), style = MaterialTheme.typography.titleSmall)
                        tpl.displayCategory()?.let { cat ->
                            Text(
                                cat,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    tpl.displaySummary()?.let { desc ->
                        Text(
                            desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Contextual `@Agent` mention and `/` slash skill suggestion bar docked directly above the
 * message composer whenever [ComposerLexicalTriggerParser.detect] finds an active token (`INV-2270`).
 */
@Composable
fun ComposerAutocompleteSuggestionBar(
    trigger: ComposerLexicalTrigger,
    agents: List<AgentDesktopSummary>,
    skills: List<SlashSkillSummary>,
    skillStatus: Int?,
    onPickAgent: (AgentDesktopSummary) -> Unit,
    onPickSkill: (SlashSkillSummary) -> Unit,
) {
    when (trigger.kind) {
        ComposerLexicalTriggerKind.AGENT_MENTION -> {
            val matches = remember(agents, trigger.query) {
                ComposerLexicalTriggerParser.filterAgents(agents, trigger.query)
            }
            if (matches.isEmpty()) return
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.management_mention_label, trigger.query),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (agent in matches) {
                            AssistChip(
                                onClick = { onPickAgent(agent) },
                                label = {
                                    val roleTag = agent.title?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                    Text("@${agent.name}$roleTag")
                                },
                            )
                        }
                    }
                }
            }
        }

        ComposerLexicalTriggerKind.SLASH_SKILL -> {
            val matches = remember(skills, trigger.query) {
                ComposerLexicalTriggerParser.filterSkills(skills, trigger.query)
            }
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = when {
                            skillStatus != null -> stringResource(skillStatus)
                            matches.isEmpty() -> stringResource(R.string.management_no_skill_match, trigger.query)
                            else -> pluralStringResource(R.plurals.management_skills_available, matches.size, matches.size)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    if (matches.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (skill in matches.take(6)) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onPickSkill(skill) },
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            val cleanName = skill.name.removePrefix("/")
                                            val argHint = skill.argumentHint?.takeIf { it.isNotBlank() }?.let { " $it" }.orEmpty()
                                            Text(
                                                if (skill.useText.isNullOrBlank()) "/$cleanName$argHint" else skill.name,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontFamily = if (skill.useText.isNullOrBlank()) FontFamily.Monospace else null,
                                            )
                                            skill.summary?.takeIf { it.isNotBlank() }?.let { desc ->
                                                Text(
                                                    desc,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                        Text(
                                            stringResource(R.string.management_fill_in),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Routine light-management panel (`GET /api/v1/routines` + `PATCH /api/v1/routines/{id}`, `INV-2270`):
 * Displays schedule, next run, last execution result, Spend Guard circuit-breaker badges, and
 * one-tap optimistic pause/resume (`enabled`) with automatic rollback.
 */
@Composable
fun RoutineLightManagementSection(
    workspace: com.lumenopen.lumenbox.inbox.WorkspaceActions,
    focusId: String?,
    onFocusConsumed: () -> Unit = {},
    openChat: (String) -> Unit,
    connectionId: String,
    isOnline: Boolean,
    coordinator: LightManagementCoordinator,
    onAccessRemoved: (() -> Unit)? = null,
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var history by remember(connectionId, focusId) { mutableStateOf(focusId) }
    var events by remember(connectionId) { mutableStateOf(false) }
    if (history != null || events) {
        AutomationHistory(workspace, history, onAccessRemoved, openChat) {
            history = null
            events = false
            onFocusConsumed()
        }
    }
    var routines by remember(connectionId) { mutableStateOf(coordinator.readCachedRoutines()) }
    var busyRoutineId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember(connectionId) { mutableStateOf<String?>(null) }

    LaunchedEffect(connectionId, isOnline) {
        routines = coordinator.readCachedRoutines()
        if (isOnline) {
            runCatching {
                routines = coordinator.refreshRoutines()
            }.onFailure { err ->
                if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                }
            }
        }
    }

    fun mutateRoutine(routineId: String, enabled: Boolean) {
        busyRoutineId = routineId
        errorMessage = null
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch {
            try {
                routines = coordinator.setRoutinePatchOptimistic(
                    routineId = routineId,
                    enabled = enabled,
                    onOptimisticApplied = { optimistic -> routines = optimistic },
                )
            } catch (err: ApiEnvelopeException) {
                routines = coordinator.readCachedRoutines()
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved?.invoke()
                } else {
                    errorMessage = context.getString(
                        R.string.management_routine_update_failed_rolled_back,
                        err.envelope.code,
                        err.envelope.error,
                    )
                }
            } catch (err: Throwable) {
                routines = coordinator.readCachedRoutines()
                errorMessage = when (err) {
                    is LightManagementException -> err.reason.text(context, err.argument)
                    is OrganisationAuthException -> err.failureText(context)
                    else -> err.message ?: context.getString(R.string.management_routine_update_failed)
                }
            } finally {
                busyRoutineId = null
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.management_automations_title, routines.size), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(R.string.management_automations_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isOnline) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                errorMessage = null
                                runCatching {
                                    routines = coordinator.refreshRoutines()
                                }.onFailure { err ->
                                    if (err is ApiEnvelopeException && err.envelope.isAccessRemoved) {
                                        onAccessRemoved?.invoke()
                                    } else {
                                        errorMessage = err.failureText(context)
                                    }
                                }
                            }
                        }
                    ) {
                        Text(stringResource(R.string.management_refresh))
                    }
                }
            }

            errorMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            TextButton(onClick = { events = true }, enabled = isOnline) { Text(stringResource(R.string.parity_events)) }
            if (routines.isEmpty()) {
                Text(
                    stringResource(R.string.management_automations_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (routine in routines.sortedByDescending { it.id == focusId }) {
                    HorizontalDivider()
                    RoutineItemCardRow(
                        item = routine,
                        isOnline = isOnline,
                        isBusy = busyRoutineId != null,
                        onToggleEnabled = { nextEnabled -> mutateRoutine(routine.id, enabled = nextEnabled) },
                    )
                    TextButton(enabled = isOnline, onClick = { history = routine.id }) {
                        Text(stringResource(R.string.parity_history))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutineItemCardRow(
    item: RoutineItemSummary,
    isOnline: Boolean,
    isBusy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(
                        item.agentName ?: item.agentId,
                        stringResource(R.string.management_schedule, item.schedule),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val label = stringResource(if (item.enabled) R.string.parity_pause_run else R.string.parity_resume_run)
            val description = stringResource(R.string.parity_routine_control, label, item.name)
            Row(
                modifier = Modifier.semantics { contentDescription = description }.toggleable(
                    value = item.enabled,
                    enabled = isOnline && !isBusy,
                    role = Role.Switch,
                    onValueChange = onToggleEnabled,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(label, modifier = Modifier.clearAndSetSemantics { })
                Switch(checked = item.enabled, enabled = isOnline && !isBusy, onCheckedChange = null)
            }
        }

        item.hold?.let { hold ->
            Text(stringResource(R.string.parity_held, hold.reason), color = MaterialTheme.colorScheme.error)
            hold.at?.let { Text(stringResource(R.string.parity_paused_at, workspaceMoment(it)), style = MaterialTheme.typography.bodySmall) }
        }
        if (item.hold == null && item.spendGuardPaused) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val spendGuardReason = item.spendGuardReason?.takeIf { it.isNotBlank() }
                Text(
                    text = if (spendGuardReason == null) {
                        stringResource(R.string.management_spend_guard)
                    } else {
                        stringResource(R.string.management_spend_guard_reason, spendGuardReason)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                item.nextRunAt?.takeIf { it.isNotBlank() }?.let { next ->
                    Text(stringResource(R.string.management_next_run, workspaceMoment(next)), style = MaterialTheme.typography.labelSmall)
                }
                if (item.lastStatus.isNullOrBlank()) {
                    item.lastRunAt?.let { Text(stringResource(R.string.parity_last_run, workspaceMoment(it))) }
                }
                item.lastStatus?.takeIf { it.isNotBlank() }?.let { status ->
                    val lastTime = item.lastRunAt?.takeIf { it.isNotBlank() }?.let { " (${workspaceMoment(it)})" }.orEmpty()
                    Text(
                        stringResource(R.string.management_last_result, status, lastTime),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

        }
    }
}
