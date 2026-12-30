package com.lumenopen.lumenbox.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.contract.InboxDecisionItem
import com.lumenopen.lumenbox.inbox.NeedsYouOrdering
import com.lumenopen.lumenbox.roster.AgentAttention
import com.lumenopen.lumenbox.roster.NeedsYouEntry
import com.lumenopen.lumenbox.roster.NeedsYouTotals
import com.lumenopen.lumenbox.roster.RosterRow

internal enum class RosterRead {
    OFFLINE, LOADING, FAILED, COMPLETE;

    @StringRes
    fun emptyMessage(personal: Boolean): Int = when (this) {
        OFFLINE -> if (personal) R.string.roster_offline_mac else R.string.roster_offline_org
        LOADING -> R.string.roster_loading
        FAILED -> R.string.roster_load_failed
        COMPLETE -> if (personal) R.string.roster_empty_installation else R.string.roster_empty_org
    }
}

/**
 * The first screen (`INV-2760`): what waits on the person over every installation in one box on
 * top, then one row per agent in the order the person should look at them, each saying the one
 * thing that can be said about it now. The second line of a row is a status sentence — never a
 * message excerpt — so the roster reads without opening anything.
 *
 * Nothing here names a language: the words come from the resources, and the data an assertion can
 * hold on to comes from the rows themselves (`testTag`s carry the agent's id).
 */
@Composable
fun RosterScreen(
    rows: List<RosterRow>,
    teams: List<String>,
    @StringRes emptyMessage: Int,
    onRetryRoster: (() -> Unit)?,
    /** For each waiting agent, what its tightest item waits for: which waiting word the row says. */
    waitingLevelByAgent: Map<String, NeedsYouOrdering.Level>,
    totals: NeedsYouTotals,
    installationCount: Int,
    selectedTeam: String?,
    onSelectTeam: (String?) -> Unit,
    onOpenAgent: (RosterRow) -> Unit,
    onOpenNeedsYouEntry: (NeedsYouEntry) -> Unit,
    onOpenAllNeedsYou: () -> Unit,
    onOpenAllConversations: () -> Unit,
    onWatchDesktop: (RosterRow) -> Unit,
    /** Said above the rows when a tap on an agent could not be answered (`INV-2760`). */
    notice: String? = null,
    modifier: Modifier = Modifier,
) {
    // The moments on the rows are said again as time passes (`INV-2760`): one clock for the whole
    // roster, advancing once a minute while the roster is composed — not one timer per row.
    var minuteTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            minuteTick += 1
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NeedsYouBox(
            totals = totals,
            installationCount = installationCount,
            onOpenEntry = onOpenNeedsYouEntry,
            onOpenAll = onOpenAllNeedsYou,
        )

        // The conversation directory stays reachable from here, as 全部对话 (INV-2760).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenAllConversations)
                .padding(vertical = 4.dp)
                .testTag("roster-open-directory"),
        ) {
            Text(
                text = stringResource(R.string.roster_open_all_conversations),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        TeamFilterRow(teams = teams, selectedTeam = selectedTeam, onSelectTeam = onSelectTeam)

        notice?.let { said ->
            Text(
                text = said,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("roster-notice"),
            )
        }

        if (onRetryRoster != null) {
            Text(
                text = stringResource(if (rows.isEmpty() && teams.isEmpty()) emptyMessage else R.string.roster_refresh_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onRetryRoster) {
                Text(stringResource(R.string.organisation_discovery_retry))
            }
        }

        if (rows.isEmpty() && (onRetryRoster == null || teams.isNotEmpty())) {
            Text(
                text = stringResource(
                    // No team is a team the filter can name: no agents at all against none on this team.
                    if (teams.isEmpty()) emptyMessage else R.string.roster_team_empty,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp)
                    .testTag("roster-empty"),
            )
        } else {
            for (row in rows) {
                AgentRosterRow(
                    row = row,
                    waitingLevel = waitingLevelByAgent[row.agentId],
                    minuteTick = minuteTick,
                    onOpen = { onOpenAgent(row) },
                    onWatchDesktop = { onWatchDesktop(row) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
    }
}

/** What waits on the person, over every installation (`INV-2760`): the box on the first screen. */
@Composable
private fun NeedsYouBox(
    totals: NeedsYouTotals,
    installationCount: Int,
    onOpenEntry: (NeedsYouEntry) -> Unit,
    onOpenAll: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("roster-needs-you-box"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val showInstallationNames = installationCount > 1
            val complete = installationCount > 0 && totals.unreachable.isEmpty()
            Text(
                text = when {
                    complete -> stringResource(R.string.inbox_box_title, totals.count)
                    totals.count > 0 -> stringResource(R.string.inbox_box_partial_title, totals.count)
                    else -> stringResource(R.string.shell_segment_needs_you)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            if (totals.count == 0) {
                Text(
                    text = stringResource(
                        when {
                            complete -> R.string.inbox_box_none
                            totals.unreachable.size < installationCount -> R.string.inbox_box_partial_none
                            else -> R.string.inbox_box_unknown
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for ((index, entry) in totals.tightest.withIndex()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenEntry(entry) }
                            .padding(vertical = 2.dp)
                            .testTag("roster-box-row-$index"),
                    ) {
                        Text(
                            text = needsYouEntryLine(entry, showInstallationNames),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                        )
                    }
                }
                if (totals.more > 0) {
                    Text(
                        text = pluralStringResource(R.plurals.inbox_box_more, totals.more, totals.more),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { onOpenAll() }
                            .padding(vertical = 2.dp)
                            .testTag("roster-box-more"),
                    )
                }
            }
            if (totals.unreachable.isNotEmpty()) {
                // An installation that cannot be reached is not counted; its name stands under the box.
                Text(
                    text = pluralStringResource(
                        R.plurals.inbox_box_unreachable,
                        totals.unreachable.size,
                        totals.unreachable.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("roster-box-unreachable"),
                )
                Text(
                    text = totals.unreachable.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** One waiting thing in one line: what it waits for, its title, its agent, and where it is from when asked. */
@Composable
internal fun needsYouEntryLine(entry: NeedsYouEntry, showInstallationName: Boolean): String {
    val verb = when (NeedsYouOrdering.levelOf(entry.item)) {
        NeedsYouOrdering.Level.CONFIRMATION -> stringResource(R.string.roster_status_waiting_confirmation)
        NeedsYouOrdering.Level.QUESTION -> stringResource(R.string.roster_status_waiting_reply)
        NeedsYouOrdering.Level.REST -> stringResource(R.string.roster_status_waiting_other)
    }
    val agent = entry.item.agentName ?: entry.item.agentId
    val title = (entry.item as? InboxDecisionItem.ToolApproval)?.let { approvalSubject(it) } ?: entry.item.summary
    return when {
        // With no agent to name (an organisation's own confirmation, say), the line has no agent in
        // it — but still the installation it came from, when that is asked for.
        agent == null && showInstallationName ->
            stringResource(R.string.inbox_box_row_plain_elsewhere, verb, title, entry.installationName)
        agent == null -> stringResource(R.string.inbox_box_row_plain, verb, title)
        showInstallationName -> stringResource(R.string.inbox_box_row_elsewhere, verb, title, agent, entry.installationName)
        else -> stringResource(R.string.inbox_box_row, verb, title, agent)
    }
}

/**
 * What waits on the other installations, under this one's own list on 事 › 需要你: one group each, a
 * row to a thing. A row only opens where the thing waits — switching to its installation first — so
 * every answer is still given through that installation's own coordinator.
 */
@Composable
internal fun NeedsYouElsewhereSection(entries: List<NeedsYouEntry>, onOpenEntry: (NeedsYouEntry) -> Unit) {
    for ((installationId, waiting) in entries.groupBy { it.installationId }) {
        Card(modifier = Modifier.fillMaxWidth().testTag("needs-you-elsewhere-$installationId")) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    stringResource(R.string.inbox_elsewhere_title, waiting.first().installationName, waiting.size),
                    style = MaterialTheme.typography.titleMedium,
                )
                for (entry in waiting) {
                    Text(
                        text = needsYouEntryLine(entry, showInstallationName = false),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenEntry(entry) }
                            .heightIn(min = 48.dp)
                            .wrapContentHeight()
                            .testTag("needs-you-elsewhere-row-${entry.item.id}"),
                    )
                }
            }
        }
    }
}

/** `全部团队` and one chip per team: what the roster's filter offers (`INV-2760`). */
@Composable
private fun TeamFilterRow(
    teams: List<String>,
    selectedTeam: String?,
    onSelectTeam: (String?) -> Unit,
) {
    // With no team to offer and none chosen there is nothing to filter by. A team that was
    // chosen and then emptied is still chosen: its way out — 全部团队 — stays on offer.
    if (teams.isEmpty() && selectedTeam == null) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = selectedTeam == null,
            onClick = { onSelectTeam(null) },
            label = { Text(stringResource(R.string.roster_team_all)) },
            modifier = Modifier.testTag("roster-team-all"),
        )
        for (team in teams) {
            FilterChip(
                selected = selectedTeam == team,
                onClick = { onSelectTeam(team) },
                label = { Text(team) },
                modifier = Modifier.testTag("roster-team-$team"),
            )
        }
    }
}

/** One agent of the roster: the dot, the name and role, the moment its chat changed, and the sentence. */
@Composable
private fun AgentRosterRow(
    row: RosterRow,
    waitingLevel: NeedsYouOrdering.Level?,
    minuteTick: Int,
    onOpen: () -> Unit,
    onWatchDesktop: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(vertical = 4.dp)
            .testTag("roster-row-${row.agentId}"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (row.attention == AgentAttention.IDLE) "○" else "●",
                style = MaterialTheme.typography.titleSmall,
                color = when (row.attention) {
                    AgentAttention.WAITING_FOR_YOU -> MaterialTheme.colorScheme.primary
                    AgentAttention.WORKING -> MaterialTheme.colorScheme.tertiary
                    AgentAttention.HAS_NEWS -> MaterialTheme.colorScheme.secondary
                    AgentAttention.IDLE -> MaterialTheme.colorScheme.outline
                },
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = row.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                    )
                    row.title?.takeIf { it.isNotBlank() }?.let { role ->
                        Text(
                            text = role,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                RosterStatusLine(row = row, waitingLevel = waitingLevel)
            }
            row.updatedAt?.let { at ->
                // Read again whenever the roster's clock advances, so «3 minutes ago» does not
                // stay said for an hour on a roster where nothing else changed.
                remember(at, minuteTick) { LocalFormats.relative(context, at) }?.let { relative ->
                    Text(
                        text = relative,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (row.hasDesktop) {
                // A desktop this phone can watch; the words are where an assistive reader finds them.
                val desktopLabel = stringResource(R.string.roster_desktop_watchable)
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clickable(onClick = onWatchDesktop)
                        .semantics { contentDescription = desktopLabel }
                        .testTag("roster-row-desktop-${row.agentId}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text = "🖥", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** The row's second line: one sentence, said by the attention and what its tightest item waits for. */
@Composable
private fun RosterStatusLine(row: RosterRow, waitingLevel: NeedsYouOrdering.Level?) {
    val doing = row.doing
    val sentence = when {
        row.attention == AgentAttention.WAITING_FOR_YOU -> stringResource(waitingWord(waitingLevel))
        row.attention == AgentAttention.WORKING && doing != null && doing > 0 ->
            pluralStringResource(R.plurals.roster_status_doing, doing, doing)
        row.attention == AgentAttention.WORKING -> stringResource(R.string.roster_status_working_unknown)
        row.attention == AgentAttention.HAS_NEWS -> stringResource(R.string.roster_status_news)
        else -> stringResource(R.string.roster_status_idle)
    }
    Text(
        text = sentence,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.testTag("roster-row-status-${row.agentId}"),
    )
}

/** Which waiting word the row says, by what its tightest item waits for. */
@StringRes
private fun waitingWord(level: NeedsYouOrdering.Level?): Int = when (level) {
    NeedsYouOrdering.Level.CONFIRMATION -> R.string.roster_status_waiting_confirmation
    NeedsYouOrdering.Level.QUESTION -> R.string.roster_status_waiting_reply
    // Nothing of its tightest item read (the inbox is not in yet), or something only to know.
    null, NeedsYouOrdering.Level.REST -> R.string.roster_status_waiting_other
}
