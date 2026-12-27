package com.lumenopen.lumenbox.app.ui

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.*
import kotlinx.serialization.json.*
import java.net.URI

internal class CardHost(
    val accepted: Set<String>,
    val receipts: Map<String, CardReceipt>,
    val drafts: MutableMap<String, CardDraft>,
    val work: List<WorkItemSummary>,
    val openWork: (String) -> Unit,
    val send: (String, ShowUiEvent) -> Unit,
)

// Keep edits while a lazy row is offscreen, but never put form contents in saved instance state.
internal class CardDraft(val card: ShowUiCard, val surface: ShowUiSurface, previous: CardDraft?) {
    private val edited = mutableSetOf<String>()
    var data by mutableStateOf(surface.data)
    val local = mutableStateMapOf<ShowUiNode, JsonElement>()
    val decisions = mutableStateMapOf<ShowUiNode, Pair<String, String>>()

    init {
        // The host resends the whole model on a progress update. Keep fields it did not change.
        if (previous != null) {
            for (path in previous.edited) {
                if (previous.surface.data.readCardPath(path) == surface.data.readCardPath(path)) {
                    data = data.withValue(path, previous.data.readCardPath(path))
                    edited.add(path)
                }
            }
        }
    }

    fun value(node: ShowUiNode): JsonElement? = local[node] ?: node.resolve(data, node.props["value"])

    fun edit(node: ShowUiNode, value: JsonElement) {
        val path = node.path("value")
        if (path == null) local[node] = value else {
            edited.add(path)
            data = data.withValue(path, value)
        }
    }
}

@Composable
internal fun ShowUiCardView(card: ShowUiCard, host: CardHost, mark: SearchMark? = null) {
    if (card.closed) return
    val draft = remember(host.drafts, card) {
        host.drafts[card.cardId]?.takeIf { it.card == card } ?: card.surface()?.let {
            CardDraft(card, it, host.drafts[card.cardId]).also { draft -> host.drafts[card.cardId] = draft }
        }
    }
    OutlinedCard(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.outlinedCardColors(
        containerColor = MaterialTheme.colorScheme.surface,
    )) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (card.title.isNotBlank()) Text(mark.plainText(card.title), style = MaterialTheme.typography.titleMedium)
            when {
                draft != null -> key(draft) { Component(draft.surface.root, draft, host, mark) }
                card.body != null -> Text(stringResource(R.string.card_unavailable))
                else -> for (action in card.actions) {
                    Button(onClick = { host.send(card.cardId, ShowUiEvent(action.actionId)) }) { Text(action.label) }
                }
            }
        }
    }
}

@Composable
private fun Component(node: ShowUiNode, draft: CardDraft, host: CardHost, mark: SearchMark?) {
    val props = node.props
    fun read(key: String) = node.resolve(draft.data, props[key])
    fun text(key: String) = read(key).scalar
    val title = text("title")
    val label = text("label")
    val body = text("text")
    val variant = text("variant")
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme
    val gap = Arrangement.spacedBy(8.dp)
    val child: @Composable (ShowUiNode) -> Unit = { Component(it, draft, host, mark) }
    val error = props["checks"].objects.firstOrNull {
        !node.resolve(draft.data, it["condition"]).scalar.toBoolean()
    }?.get("message").scalar
    val context = LocalContext.current
    fun send(key: String) {
        val event = node.event(draft.data, key) ?: return
        if ((event.context?.toString()?.length ?: 0) > 4000) {
            Toast.makeText(context, R.string.card_too_long, Toast.LENGTH_LONG).show()
            return
        }
        if (node.kind == "Approve") {
            if (node in draft.decisions) return
            draft.decisions[node] = key to event.clientMessageId
        }
        host.send(draft.card.cardId, event)
    }
    if (title.isNotBlank()) Text(mark.plainText(title), style = type.titleSmall)
    when (node.kind) {
        "Column", "Row", "List" -> {
            if (node.kind == "Row" || text("direction") == "horizontal") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                    for (item in node.children) {
                        val weight = item.props["weight"].scalar.toFloatOrNull()?.takeIf { it.isFinite() && it > 0 } ?: 1f
                        Column(Modifier.weight(weight), verticalArrangement = gap) { child(item) }
                    }
                }
            } else Column(Modifier.fillMaxWidth(), verticalArrangement = gap) {
                for (item in node.children) child(item)
            }
        }
        "Card" -> ElevatedCard { Column(Modifier.padding(10.dp), verticalArrangement = gap) { child(node.children.single()) } }
        "Divider" -> HorizontalDivider()
        "Text" -> Text(mark.plainText(body), style = when (variant) {
            "h1", "h2" -> type.headlineSmall
            "h3", "h4" -> type.titleLarge
            "h5", "h6" -> type.titleSmall
            "caption" -> type.bodySmall
            else -> type.bodyMedium
        })
        "Icon" -> Text(iconGlyph(text("name")))
        "Markdown" -> MarkdownRichContent(body, mark = mark, onCopyCode = { copyTextToClipboard(context, it) })
        "Callout" -> Surface(shape = RoundedCornerShape(8.dp), color = tone(text("tone")).copy(alpha = .1f)) {
            Column(Modifier.fillMaxWidth().padding(10.dp)) { MarkdownRichContent(body, mark = mark) }
        }
        "Code" -> {
            Row {
                Text(text("language"), Modifier.weight(1f), style = type.labelMedium)
                TextButton(onClick = { copyTextToClipboard(context, body) }) { Text(stringResource(R.string.conversation_copy_code)) }
            }
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                for (line in body.lines()) {
                    val color = when {
                        variant != "diff" -> Color.Unspecified
                        line.startsWith("+") -> tone("ok")
                        line.startsWith("-") -> colors.error
                        else -> Color.Unspecified
                    }
                    Text(line, fontFamily = FontFamily.Monospace, color = color, style = type.bodySmall)
                }
            }
        }
        "Stat" -> {
            Text(label, style = type.labelMedium)
            Text(text("value") + text("unit"), style = type.headlineSmall)
            if (text("delta").isNotEmpty()) Text(text("delta"), color = tone(text("tone")))
        }
        "Badge" -> StatusBadge(body, text("tone"))
        "KeyValue" -> for (item in read("items").objects) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                Text(item["key"].scalar, Modifier.weight(1f))
                Text(item["value"].scalar, Modifier.weight(1f), color = tone(item["tone"].scalar))
            }
        }
        "Progress" -> {
            text("value").toFloatOrNull()?.takeIf { it.isFinite() }?.let {
                LinearProgressIndicator(progress = { it.coerceIn(0f, 100f) / 100f }, modifier = Modifier.fillMaxWidth())
                Text(it.toInt().toString() + "%", style = type.labelMedium)
            }
            if (label.isNotBlank()) Text(label)
            for (step in read("steps").objects) Row(horizontalArrangement = gap) {
                Text(when (step["status"].scalar) {
                    "done" -> "✓"
                    "doing" -> "◉"
                    "failed" -> "✕"
                    "skipped" -> "–"
                    else -> "○"
                })
                Text(listOf(step["label"].scalar, step["note"].scalar).filter(String::isNotBlank).joinToString(" · "))
            }
        }
        "TaskProgress" -> CardLink("", text("taskId"), host)
        "Link" -> CardLink(body, text("to"), host)
        "FilePreview" -> CardLink("", text("path"), host)
        "Chart" -> CardChart(read("points"), text("kind"), text("unit"), text("height").toIntOrNull() ?: 160)
        "Table" -> CardTable(node, draft, host)
        "Button" -> {
            val enabled = error.isBlank() && node.event(draft.data) != null
            val content: @Composable RowScope.() -> Unit = { child(node.children.single()) }
            if (variant == "borderless") TextButton({ send("action") }, enabled = enabled, content = content)
            else Button({ send("action") }, enabled = enabled, content = content)
        }
        "Approve" -> {
            if (text("detail").isNotBlank()) Text(text("detail"))
            val approve = node.event(draft.data, "onApprove")
            val reject = node.event(draft.data, "onReject")
            val choice = draft.decisions[node]
            val allowLabel = text("approveLabel").ifBlank { stringResource(R.string.card_approve) }
            val rejectLabel = text("rejectLabel").ifBlank { stringResource(R.string.card_reject) }
            Row(horizontalArrangement = gap) {
                Button({ send("onApprove") }, Modifier.weight(1f), enabled = choice == null && approve != null) { Text(allowLabel) }
                OutlinedButton({ send("onReject") }, Modifier.weight(1f), enabled = choice == null && reject != null) { Text(rejectLabel) }
            }
            if (choice != null) {
                val accepted = choice.first == "onApprove"
                val received = choice.second in host.accepted
                Text(
                    stringResource(if (received) R.string.card_sent else R.string.card_waiting,
                        if (accepted) allowLabel else rejectLabel),
                    color = colors.primary, style = type.titleSmall,
                )
            }
        }
        "Tabs" -> {
            var selected by remember { mutableIntStateOf(0) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = gap) {
                props["tabs"].objects.forEachIndexed { index, tab ->
                    FilterChip(selected == index, { selected = index }, { Text(node.resolve(draft.data, tab["title"]).scalar) })
                }
            }
            node.children.getOrNull(selected)?.let { child(it) }
        }
        "Modal" -> {
            var open by remember { mutableStateOf(false) }
            val trigger = node.children.first()
            TextButton({ open = true }) {
                child(if (trigger.kind == "Button") trigger.children.single() else trigger)
            }
            if (open) Dialog(onDismissRequest = { open = false }) {
                Card {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = gap) {
                        child(node.children.last())
                        TextButton({ open = false }) { Text(stringResource(R.string.board_close)) }
                    }
                }
            }
        }
        "TextField", "CheckBox", "ChoicePicker", "DateTimeInput", "Slider" -> CardInput(node, draft, label)
        else -> Text(stringResource(R.string.card_unavailable))
    }
    if (error.isNotBlank()) Text(error, color = colors.error, style = type.bodySmall)
}

@Composable
internal fun CardLink(label: String, target: String, host: CardHost) {
    val context = LocalContext.current
    val handler = LocalUriHandler.current
    when {
        isWebLink(target) -> TextButton(onClick = {
            runCatching { handler.openUri(target) }.onFailure {
                Toast.makeText(context, R.string.markdown_link_unavailable, Toast.LENGTH_SHORT).show()
            }
        }) { Text(if (label.isBlank()) target else label + " · " + URI(target).host) }
        target.matches(Regex("t[0-9]+")) || host.work.any { it.id == target } -> {
            val task = host.work.find { it.id == target }
            TextButton({ host.openWork(target) }) {
                Text(label.ifBlank { task?.title ?: target })
            }
            if (task != null) Text(workStateLabel(task.state, task.waitsOnMe))
        }
        else -> {
            Text(listOf(label, target).filter(String::isNotBlank).joinToString(" · "))
            Text(stringResource(if (target.startsWith('/')) R.string.card_file_hint else R.string.card_unavailable),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun tone(value: String): Color = when (value) {
    "danger", "failed", "error" -> MaterialTheme.colorScheme.error
    "ok", "done", "success" -> if (MaterialTheme.colorScheme.surface == Color.White) Color(0xff09663c) else MaterialTheme.colorScheme.tertiary
    "warn" -> MaterialTheme.colorScheme.secondary
    "info" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun StatusBadge(body: String, status: String) {
    val color = tone(status)
    Surface(color = color.copy(alpha = .12f), shape = RoundedCornerShape(12.dp)) {
        Text(body, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), color = color, style = MaterialTheme.typography.labelMedium)
    }
}

private fun iconGlyph(name: String) = when (name) {
    "check", "checkCircle" -> "✓"
    "warning" -> "⚠"
    "info" -> "ⓘ"
    "star" -> "★"
    "close" -> "✕"
    "add" -> "+"
    "arrowForward" -> "→"
    "arrowBack" -> "←"
    else -> name
}
