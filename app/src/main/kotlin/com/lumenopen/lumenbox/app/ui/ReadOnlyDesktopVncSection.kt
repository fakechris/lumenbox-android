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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumenopen.lumenbox.contract.ApiEnvelopeException
import com.lumenopen.lumenbox.desktop.AgentDesktopSummary
import com.lumenopen.lumenbox.desktop.DesktopClipboardRefusal
import com.lumenopen.lumenbox.desktop.DesktopViewerSessionState
import com.lumenopen.lumenbox.desktop.ReadOnlyDesktopSessionCoordinator
import com.lumenopen.lumenbox.desktop.RfbFrameSnapshot
import com.lumenopen.lumenbox.generated.models.DesktopClipboardRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class DesktopLanguage {
    Chinese, English;

    operator fun invoke(zh: String, en: String): String = if (this == Chinese) zh else en
}

@Composable
private fun desktopLanguage(): DesktopLanguage =
    if (LocalConfiguration.current.locales[0]?.language == "zh") DesktopLanguage.Chinese else DesktopLanguage.English

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadOnlyDesktopVncSection(
    connectionId: String,
    isOnline: Boolean,
    coordinator: ReadOnlyDesktopSessionCoordinator,
    onAccessRemoved: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val say = desktopLanguage()
    val lifecycleOwner = LocalLifecycleOwner.current
    val sessionState by coordinator.state.collectAsState()

    var agents by remember(connectionId) { mutableStateOf(coordinator.readCachedAgents()) }
    var selectedAgentId by rememberSaveable(connectionId) {
        mutableStateOf(agents.firstOrNull { it.hasDesktop }?.id ?: agents.firstOrNull()?.id)
    }
    var actionError by remember(connectionId) { mutableStateOf<String?>(null) }

    LaunchedEffect(connectionId, isOnline) {
        if (isOnline) {
            try {
                val refreshed = coordinator.refreshAgents()
                agents = refreshed
                if (selectedAgentId == null || refreshed.none { it.id == selectedAgentId }) {
                    selectedAgentId = refreshed.firstOrNull { it.hasDesktop }?.id ?: refreshed.firstOrNull()?.id
                }
            } catch (err: ApiEnvelopeException) {
                if (err.envelope.isAccessRemoved) {
                    onAccessRemoved()
                } else {
                    actionError = say("读取 Agent 列表失败", "Could not load agents") +
                        " (${err.envelope.code}): ${err.envelope.error}"
                }
            } catch (err: Throwable) {
                actionError = err.message
            }
        }
    }

    // Immediate resource teardown when backgrounded (`ON_STOP`) or navigated away (`onDispose`).
    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                coordinator.disconnect(say("应用进入后台，已释放只读桌面流", "Desktop disconnected when the app went into the background"))
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            coordinator.disconnect(say("离开桌面页面，已释放只读桌面流", "Desktop view closed"))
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
                        Text(say("只读桌面观看 (RFB 3.8)", "Live desktop (RFB 3.8)"), style = MaterialTheme.typography.titleMedium)
                        Text(
                            say("60 秒单次观看票据 · 不发送触控或键盘输入", "Single-use 60-second ticket · No touch or keyboard input"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    AssistChip(
                        onClick = {},
                        label = { Text(say("仅观看", "View only")) },
                    )
                }

                if (agents.isEmpty()) {
                    Text(
                        if (isOnline) say("当前安装暂无可用桌面 Agent。", "No agent desktops are available.")
                        else say("当前离线，连接恢复后可选择 Agent 观看实时桌面。", "Reconnect to watch a live desktop."),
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
                                onClick = { selectedAgentId = agent.id },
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
                        onClick = {
                            val target = selectedAgentId ?: return@Button
                            actionError = null
                            scope.launch {
                                try {
                                    coordinator.startWatching(target)
                                } catch (err: ApiEnvelopeException) {
                                    if (err.envelope.isAccessRemoved) {
                                        onAccessRemoved()
                                    } else {
                                        actionError = say("启动桌面观看失败", "Could not open the desktop") +
                                            " (${err.envelope.code}): ${err.envelope.error}"
                                    }
                                } catch (err: Throwable) {
                                    actionError = err.message ?: say("无法建立只读桌面连接", "Could not connect to the read-only desktop")
                                }
                            }
                        },
                    ) {
                        Text(if (isStreaming) say("重新连接", "Reconnect") else say("观看实时桌面", "Watch live desktop"))
                    }

                    if (isStreaming) {
                        OutlinedButton(
                            onClick = { coordinator.disconnect(say("已手动停止观看桌面", "Desktop disconnected")) },
                        ) {
                            Text(say("断开连接", "Disconnect"))
                        }
                    }

                    if (sessionState is DesktopViewerSessionState.WatchingReadOnly) {
                        OutlinedButton(
                            onClick = { coordinator.requestFullRefresh() },
                        ) {
                            Text(say("全帧刷新", "Refresh"))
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
                        say("正在为 ${st.agentId} 申请 60 秒单次只读票据…", "Requesting a 60-second view ticket for ${st.agentId}…"),
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }

            is DesktopViewerSessionState.ConnectingStream -> {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        say("正在连接只读桌面…", "Connecting to the read-only desktop…"),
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
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "${st.agentId}：${st.reason}",
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall,
                    )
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
    val say = desktopLanguage()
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
                    val title = snapshot.desktopName.ifBlank { say("Agent 桌面", "Agent desktop") }
                    Text(
                        "$title · ${snapshot.width}×${snapshot.height} · ${say("帧", "Frame")} #${snapshot.frameNumber}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        say("双指缩放 / 单指平移（不向远端发送点击或按键）", "Pinch to zoom or drag to pan. No clicks or keystrokes are sent."),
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
                        Text(say("重置缩放", "Reset zoom"))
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
                    contentDescription = say("只读桌面实时画面 (${snapshot.desktopName})", "Live read-only desktop (${snapshot.desktopName})"),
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
    val say = desktopLanguage()
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    val failed = say("无法使用桌面剪贴板。请检查连接后重试。", "Could not use the desktop clipboard. Check your connection and try again.")

    fun runAction(paste: Boolean) {
        if (busy || clipboard == null) return
        busy = true
        status = null
        scope.launch {
            try {
                val request = if (paste) {
                    val text = clipboard.primaryClip?.let { if (it.itemCount == 0) null else it.getItemAt(0).text?.toString() }
                    if (text.isNullOrEmpty()) {
                        status = say("手机剪贴板没有文字。请先复制文字。", "Your phone clipboard has no text. Copy some text first.")
                        return@launch
                    }
                    DesktopClipboardRequest(text = text, paste = true)
                } else DesktopClipboardRequest()
                val result = coordinator.clipboard(agentId, request)
                if (paste) {
                    status = if (result.pasted == true) say("已粘贴到桌面。", "Pasted into the desktop.")
                    else say(
                        "文字已放到桌面剪贴板。更新沙盒后即可直接粘贴。",
                        "Text is on the desktop’s clipboard. Update the box to paste directly.",
                    )
                } else if (result.text.isEmpty()) {
                    status = say("桌面剪贴板为空。", "The desktop clipboard is empty.")
                } else {
                    val clip = ClipData.newPlainText(say("桌面剪贴板", "Desktop clipboard"), result.text)
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                    clipboard.setPrimaryClip(clip)
                    status = say("已复制", "Copied")
                }
            } catch (error: ApiEnvelopeException) {
                if (error.envelope.isAccessRemoved) onAccessRemoved()
                else status = when (DesktopClipboardRefusal.from(error)) {
                    DesktopClipboardRefusal.Scope -> say(
                        "此设备没有剪贴板权限。请管理员更新服务器，然后重新配对手机。",
                        "This device does not have clipboard access. Ask your administrator to update the server and pair the phone again.",
                    )
                    DesktopClipboardRefusal.DriveRole -> say(
                        "请管理员授予可操作角色，以使用桌面剪贴板。",
                        "Ask your administrator for a driver role to use the desktop clipboard.",
                    )
                    DesktopClipboardRefusal.Unavailable -> say(
                        "桌面不可用。请启动沙盒或重新连接，然后重试。",
                        "The desktop is unavailable. Start the box or reconnect, then try again.",
                    )
                    DesktopClipboardRefusal.NotFound -> say(
                        "你已无法访问此桌面。请选择其他桌面，或请管理员授予访问权限。",
                        "You can no longer access this desktop. Choose another desktop or ask your administrator for access.",
                    )
                    DesktopClipboardRefusal.Unsupported -> say(
                        "请更新 LumenBox 服务器以使用桌面剪贴板。",
                        "Update the LumenBox server to use the desktop clipboard.",
                    )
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AssistChip(
            modifier = Modifier.weight(1f),
            onClick = { runAction(paste = true) },
            enabled = enabled,
            label = { Text(say("粘贴到桌面", "Paste into desktop")) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
        )
        AssistChip(
            modifier = Modifier.weight(1f),
            onClick = { runAction(paste = false) },
            enabled = enabled,
            label = { Text(say("从桌面复制", "Copy from desktop")) },
            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
        )
    }
    status?.let {
        Text(
            text = it,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
