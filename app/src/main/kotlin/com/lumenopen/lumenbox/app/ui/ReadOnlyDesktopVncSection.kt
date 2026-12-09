package com.lumenopen.lumenbox.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.app.words.failed
import com.lumenopen.lumenbox.app.words.nextStep
import com.lumenopen.lumenbox.app.words.text
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.desktop.DesktopClipboardRefusal
import com.lumenopen.lumenbox.desktop.DesktopViewerSessionState
import com.lumenopen.lumenbox.desktop.DesktopWatchException
import com.lumenopen.lumenbox.desktop.DesktopWatchProblem
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.desktop.RfbFrameSnapshot
import com.lumenopen.lumenbox.generated.models.DesktopClipboardRequest
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Where the desktop viewer starts, and what it still waits for (`INV-2760`). */
internal data class DesktopViewerStart(
    /** The agent selected to begin with. */
    val selected: String?,
    /** The agent asked for when what is held here does not have it yet; selected when the refresh brings it. */
    val askedForLater: String?,
)

/**
 * The agent asked for is selected at once when it is among [agents] — the cache holds it, so
 * nothing waits for a refresh — and otherwise waited for. Without one asked for, the first agent
 * with a desktop is selected, and failing that the first agent.
 */
internal fun desktopViewerStart(preferredAgentId: String?, agents: List<AgentDesktopSummary>): DesktopViewerStart {
    val askedForNow = preferredAgentId?.takeIf { wanted -> agents.any { it.id == wanted } }
    return DesktopViewerStart(
        selected = askedForNow ?: agents.firstOrNull { it.hasDesktop }?.id ?: agents.firstOrNull()?.id,
        askedForLater = preferredAgentId?.takeIf { wanted -> agents.none { it.id == wanted } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadOnlyDesktopVncSection(
    connectionId: String,
    isOnline: Boolean,
    coordinator: ReadOnlyDesktopSessionCoordinator,
    onAccessRemoved: () -> Unit = {},
    // The agent whose desktop was asked for (`INV-2760`): a roster row's icon names its own
    // agent, a conversation's icon the agent of that conversation. Without one, the first agent
    // that has a desktop is watched.
    preferredAgentId: String? = null,
) {
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val sessionState by coordinator.state.collectAsState()

    var agents by remember(connectionId) { mutableStateOf(coordinator.readCachedAgents()) }
    // The agent asked for is selected as soon as it is known here — from the cache, or from the
    // refresh when the cache held nothing — and that once: what the person picks afterwards stands.
    val start = remember(connectionId) { desktopViewerStart(preferredAgentId, agents) }
    var askedForAgentId by remember(connectionId) { mutableStateOf(start.askedForLater) }
    var selectedAgentId by rememberSaveable(connectionId) { mutableStateOf(start.selected) }
    var actionError by remember(connectionId) { mutableStateOf<String?>(null) }

    // Resolved here so the lambdas below (effects, coroutines, callbacks) capture ready-made strings.
    val agentListLoadFailed = stringResource(R.string.desktop_agent_list_load_failed)

    LaunchedEffect(connectionId, isOnline) {
        if (isOnline) {
            try {
                val refreshed = coordinator.refreshAgents()
                agents = refreshed
                askedForAgentId?.let { wanted ->
                    if (refreshed.any { it.id == wanted }) selectedAgentId = wanted
                    askedForAgentId = null
                }
                if (selectedAgentId == null || refreshed.none { it.id == selectedAgentId }) {
                    selectedAgentId = refreshed.firstOrNull { it.hasDesktop }?.id ?: refreshed.firstOrNull()?.id
                }
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved()
                } else {
                    // The server's code and words stay in the log (`INV-2585`): the screen says one thing to do.
                    Log.w(TAG_DESKTOP_SECTION, "refreshing the desktop agent list failed: ${err.envelope.code} ${err.envelope.error}")
                    actionError = agentListLoadFailed
                }
            } catch (err: DesktopWatchException) {
                actionError = err.problem.text(context)
            } catch (err: Throwable) {
                Log.w(TAG_DESKTOP_SECTION, "refreshing the desktop agent list failed: " + failureName(err))
                actionError = agentListLoadFailed
            }
        }
    }

    // Immediate resource teardown when backgrounded (`ON_STOP`) or navigated away (`onDispose`).
    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                coordinator.disconnect(DesktopWatchProblem.RELEASED_BACKGROUND)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            coordinator.disconnect(DesktopWatchProblem.RELEASED_ON_PAGE_LEAVE)
        }
    }

    // Starts watching an agent's desktop, from the button or from the card of a watch that ended
    // (`INV-2585`). A failure is said once, by that card: how it ended, what to do next, and the way
    // to watch again. What the server or the stream actually said stays in the log.
    fun watch(agentId: String) {
        actionError = null
        scope.launch {
            try {
                coordinator.startWatching(agentId)
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved()
                } else {
                    Log.w(TAG_DESKTOP_SECTION, "starting the desktop watch failed: ${err.envelope.code} ${err.envelope.error}")
                }
            } catch (_: DesktopWatchException) {
                // The card of the watch that ended says it, with what to do next.
            } catch (err: Throwable) {
                Log.w(TAG_DESKTOP_SECTION, "starting the desktop watch failed: " + failureName(err))
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.desktop_read_only_viewing), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.desktop_ticket_note),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    AssistChip(
                        onClick = {},
                        label = { Text(stringResource(R.string.desktop_view_only)) },
                    )
                }

                if (agents.isEmpty()) {
                    Text(
                        if (isOnline) stringResource(R.string.desktop_no_agents)
                        else stringResource(R.string.desktop_offline),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (agent in agents) {
                            FilterChip(
                                selected = selectedAgentId == agent.id,
                                // A pick puts the preference away: the refresh does not select over it.
                                onClick = {
                                    askedForAgentId = null
                                    selectedAgentId = agent.id
                                },
                                enabled = agent.hasDesktop,
                                label = {
                                    val rolePart = agent.title?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                    Text("${agent.name}$rolePart")
                                },
                            )
                        }
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val isStreaming = sessionState is DesktopViewerSessionState.WatchingReadOnly ||
                        sessionState is DesktopViewerSessionState.ConnectingStream ||
                        sessionState is DesktopViewerSessionState.RequestingViewTicket

                    Button(
                        enabled = isOnline && !selectedAgentId.isNullOrBlank(),
                        onClick = { selectedAgentId?.let { watch(it) } },
                    ) {
                        Text(if (isStreaming) stringResource(R.string.desktop_reconnect) else stringResource(R.string.desktop_watch_live))
                    }

                    if (isStreaming) {
                        OutlinedButton(
                            onClick = { coordinator.disconnect(DesktopWatchProblem.STOPPED_BY_USER) },
                        ) {
                            Text(stringResource(R.string.desktop_disconnect))
                        }
                    }

                    if (sessionState is DesktopViewerSessionState.WatchingReadOnly) {
                        OutlinedButton(
                            onClick = { coordinator.requestFullRefresh() },
                        ) {
                            Text(stringResource(R.string.desktop_full_frame_refresh))
                        }
                    }
                }
            }
        }

        actionError?.let { errText ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = errText,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        when (val st = sessionState) {
            DesktopViewerSessionState.Idle -> Unit
            is DesktopViewerSessionState.RequestingViewTicket -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.desktop_requesting_ticket, st.agentId),
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is DesktopViewerSessionState.ConnectingStream -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.desktop_connecting),
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is DesktopViewerSessionState.WatchingReadOnly -> {
                ReadOnlyDesktopVncCanvasCard(snapshot = st.snapshot) {
                    DesktopClipboardActions(st.agentId, isOnline, coordinator, onAccessRemoved)
                }
            }

            is DesktopViewerSessionState.Disconnected -> {
                // One hint for a watch that ended: how it ended, what to do next, and the way to
                // watch again. The raw cause stays in `detail`, for logs (`INV-2585`).
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.desktop_watch_ended_line, st.agentId, st.reason.text()),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        st.reason.nextStep()?.let { step ->
                            Text(text = step, style = MaterialTheme.typography.bodySmall)
                        }
                        if (st.reason.failed) {
                            OutlinedButton(enabled = isOnline, onClick = { watch(st.agentId) }) {
                                Text(stringResource(R.string.desktop_reconnect))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Purely local pinch-to-zoom and pan canvas (`docs/110 §4.4`):
 * - Converts `RfbFrameSnapshot.argbPixels` into an immutable `Bitmap.Config.ARGB_8888`.
 * - Pinch/pan gestures mutate local `scale` / `offsetX` / `offsetY` via `graphicsLayer` ONLY;
 *   zero touch or keyboard events are ever forwarded to [ReadOnlyDesktopSessionCoordinator].
 * - Uses `rememberSaveable` so zoom/pan state survives portrait/landscape rotation smoothly.
 */
@Composable
fun ReadOnlyDesktopVncCanvasCard(
    snapshot: RfbFrameSnapshot,
    clipboardActions: @Composable () -> Unit,
) {
    val defaultTitle = stringResource(R.string.desktop_default_title)
    val frameLabel = stringResource(R.string.desktop_frame)
    var scale by rememberSaveable { mutableFloatStateOf(1f) }
    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }
    var offsetY by rememberSaveable { mutableFloatStateOf(0f) }

    val imageBitmap = remember(snapshot.frameNumber, snapshot.width, snapshot.height) {
        Bitmap.createBitmap(
            snapshot.argbPixels,
            snapshot.width,
            snapshot.height,
            Bitmap.Config.ARGB_8888,
        ).asImageBitmap()
    }
    val safeAspect = (snapshot.width.toFloat() / snapshot.height.coerceAtLeast(1).toFloat())
        .coerceIn(0.5f, 3.0f)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val title = snapshot.desktopName.ifBlank { defaultTitle }
                    Text(
                        "$title · ${snapshot.width}×${snapshot.height} · $frameLabel #${snapshot.frameNumber}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        stringResource(R.string.desktop_gesture_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (scale != 1f || offsetX != 0f || offsetY != 0f) {
                    OutlinedButton(
                        onClick = {
                            scale = 1f
                            offsetX = 0f
                            offsetY = 0f
                        },
                    ) {
                        Text(stringResource(R.string.desktop_reset_zoom))
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(safeAspect)
                    .heightIn(min = 180.dp)
                    .clipToBounds()
                    .background(Color(0xFF101418))
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = nextScale
                            if (nextScale <= 1.001f) {
                                offsetX = 0f
                                offsetY = 0f
                            } else {
                                val maxX = (size.width * (nextScale - 1f)) / 2f
                                val maxY = (size.height * (nextScale - 1f)) / 2f
                                offsetX = (offsetX + pan.x).coerceIn(-maxX, maxX)
                                offsetY = (offsetY + pan.y).coerceIn(-maxY, maxY)
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = stringResource(R.string.desktop_live_view_description, snapshot.desktopName),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        },
                )
            }
            clipboardActions()
        }
    }
}

@Composable
private fun DesktopClipboardActions(
    agentId: String,
    isOnline: Boolean,
    coordinator: ReadOnlyDesktopSessionCoordinator,
    onAccessRemoved: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    // Resolved here so `runAction` and its coroutine capture ready-made strings.
    val failed = stringResource(R.string.desktop_clipboard_failed)
    val phoneClipboardEmpty = stringResource(R.string.desktop_phone_clipboard_empty)
    val pasted = stringResource(R.string.desktop_pasted)
    val pastedToClipboard = stringResource(R.string.desktop_pasted_to_clipboard)
    val clipboardEmpty = stringResource(R.string.desktop_clipboard_empty)
    val clipLabel = stringResource(R.string.desktop_clipboard_label)
    val copied = stringResource(R.string.desktop_copied)
    val scopeRefused = stringResource(R.string.desktop_clipboard_scope_refused)
    val roleRefused = stringResource(R.string.desktop_clipboard_role_refused)
    val desktopUnavailable = stringResource(R.string.desktop_clipboard_unavailable)
    val desktopNotFound = stringResource(R.string.desktop_clipboard_not_found)
    val clipboardUnsupported = stringResource(R.string.desktop_clipboard_unsupported)

    fun runAction(paste: Boolean) {
        if (busy || clipboard == null) return
        busy = true
        status = null
        scope.launch {
            try {
                val request = if (paste) {
                    val text = clipboard.primaryClip?.let { if (it.itemCount == 0) null else it.getItemAt(0).text?.toString() }
                    if (text.isNullOrEmpty()) {
                        status = phoneClipboardEmpty
                        return@launch
                    }
                    DesktopClipboardRequest(text = text, paste = true)
                } else DesktopClipboardRequest()
                val result = coordinator.clipboard(agentId, request)
                if (paste) {
                    status = if (result.pasted == true) pasted else pastedToClipboard
                } else if (result.text.isEmpty()) {
                    status = clipboardEmpty
                } else {
                    val clip = ClipData.newPlainText(clipLabel, result.text)
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                    clipboard.setPrimaryClip(clip)
                    status = copied
                }
            } catch (error: ApiEnvelopeException) {
                if (error.envelope.isAccessRemoved) onAccessRemoved()
                else status = when (DesktopClipboardRefusal.from(error)) {
                    DesktopClipboardRefusal.Scope -> scopeRefused
                    DesktopClipboardRefusal.DriveRole -> roleRefused
                    DesktopClipboardRefusal.Unavailable -> desktopUnavailable
                    DesktopClipboardRefusal.NotFound -> desktopNotFound
                    DesktopClipboardRefusal.Unsupported -> clipboardUnsupported
                    DesktopClipboardRefusal.Failed -> failed
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                status = failed
            } finally {
                busy = false
            }
        }
    }

    val enabled = isOnline && !busy && clipboard != null
    Text(
        text = status.orEmpty(),
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        minLines = 2,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AssistChip(
            modifier = Modifier.weight(1f),
            onClick = { runAction(paste = true) },
            enabled = enabled,
            label = { Text(stringResource(R.string.desktop_paste_to_desktop)) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        AssistChip(
            modifier = Modifier.weight(1f),
            onClick = { runAction(paste = false) },
            enabled = enabled,
            label = { Text(stringResource(R.string.desktop_copy_from_desktop)) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
        )
    }
}

private const val TAG_DESKTOP_SECTION = "ReadOnlyDesktopVncSection"
