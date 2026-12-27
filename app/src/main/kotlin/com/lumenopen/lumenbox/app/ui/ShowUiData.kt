package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.*
import kotlinx.serialization.json.*

@Composable
internal fun CardTable(node: ShowUiNode, draft: CardDraft, host: CardHost) {
    val props = node.props
    val rows = node.resolve(draft.data, props["rows"]).objects
    val columns = props["columns"].objects.ifEmpty {
        rows.flatMap { it.keys }.distinct().map { key ->
            buildJsonObject {
                put("key", key)
                put("label", key)
                if (rows.all { (it[key] as? JsonPrimitive)?.doubleOrNull != null }) put("kind", "number")
            }
        }
    }
    val keyField = props["rowKey"].scalar.ifBlank { columns.firstOrNull()?.get("key").scalar }
    val selectable = props["selectable"].scalar.toBoolean()
    val selected = draft.value(node).selected()
    var sort by remember { mutableStateOf<String?>(null) }
    var descending by remember { mutableStateOf(false) }
    val sorted = remember(rows, sort, descending) {
        val field = sort ?: return@remember rows
        val result = rows.sortedWith(compareBy<JsonObject> { it[field].scalar.toDoubleOrNull() }.thenBy { it[field].scalar })
        if (descending) result.asReversed() else result
    }
    val keys = sorted.map { it[keyField].scalar }.toSet()
    val selectAll = stringResource(R.string.card_select_all)
    Column(Modifier.horizontalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selectable) Checkbox(keys.isNotEmpty() && selected.containsAll(keys), { checked ->
                draft.edit(node, if (checked) keys.asValues() else JsonArray(emptyList()))
            }, Modifier.semantics { contentDescription = selectAll })
            for (column in columns) {
                val field = column["key"].scalar
                val suffix = if (field != sort) "" else if (descending) " ↓" else " ↑"
                Text(column["label"].scalar + suffix, Modifier.width(120.dp)
                    .clickable(enabled = props["sortable"].scalar != "false") {
                        descending = sort == field && !descending
                        sort = field
                    }.padding(8.dp), textAlign = column.alignment(), style = MaterialTheme.typography.labelLarge)
            }
        }
        for (row in sorted) {
            val key = row[keyField].scalar
            val checked = key in selected
            val modifier = if (!selectable) Modifier else Modifier.toggleable(checked, role = Role.Checkbox) {
                draft.edit(node, draft.value(node).selected().toggle(key).asValues())
            }
            Row(modifier.heightIn(min = if (selectable) 48.dp else 36.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selectable) Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { Checkbox(checked, null) }
                for (column in columns) {
                    val value = row[column["key"].scalar].scalar
                    Box(Modifier.width(120.dp).padding(8.dp)) {
                        when (column["kind"].scalar) {
                            "badge" -> StatusBadge(value, value.lowercase())
                            "link" -> CardLink("", value, host)
                            else -> Text(value, Modifier.fillMaxWidth(), textAlign = column.alignment(), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
    if (rows.isEmpty()) Text(stringResource(R.string.card_empty_table))
    val caption = node.resolve(draft.data, props["caption"]).scalar
    if (caption.isNotBlank()) Text(caption, style = MaterialTheme.typography.bodySmall)
}

private fun JsonObject.alignment() =
    if (get("align").scalar == "end" || get("kind").scalar == "number") TextAlign.End else TextAlign.Start

@Composable
internal fun CardChart(raw: JsonElement?, kind: String, unit: String, height: Int) {
    val points = (raw as? JsonArray).orEmpty().mapNotNull {
        val point = it as? JsonObject
        val value = (point?.get("value") ?: it).scalar
        value.toFloatOrNull()?.takeIf(Float::isFinite)?.let { y -> (point?.get("label").scalar + " " + value + unit) to y }
    }
    if (points.isEmpty()) {
        Text(stringResource(R.string.card_empty_table))
        return
    }
    val min = minOf(0f, points.minOf { it.second })
    val max = maxOf(0f, points.maxOf { it.second })
    val range = (max.toDouble() - min).takeIf { it > 0 } ?: 1.0
    val color = MaterialTheme.colorScheme.primary
    val axis = MaterialTheme.colorScheme.outline
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val plotWidth = maxOf(maxWidth, 72.dp * points.size)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column(Modifier.width(plotWidth)) {
                Canvas(Modifier.fillMaxWidth().height(height.coerceIn(60, 600).dp).padding(5.dp)) {
                    fun y(value: Float) = ((max.toDouble() - value) / range * size.height).toFloat()
                    val step = size.width / points.size
                    val zero = y(0f)
                    drawLine(axis, Offset(0f, zero), Offset(size.width, zero))
                    var previous: Offset? = null
                    points.forEachIndexed { index, (_, value) ->
                        val point = Offset(step * (index + .5f), y(value))
                        if (kind == "line") {
                            previous?.let { drawLine(color, it, point, 2.dp.toPx()) }
                            drawCircle(color, 4.dp.toPx(), point)
                            previous = point
                        } else {
                            drawRect(color, Offset(point.x - step * .3f, minOf(point.y, zero)),
                                Size(step * .6f, kotlin.math.abs(point.y - zero)))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 5.dp)) {
                    for ((label, _) in points) {
                        Text(label, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
