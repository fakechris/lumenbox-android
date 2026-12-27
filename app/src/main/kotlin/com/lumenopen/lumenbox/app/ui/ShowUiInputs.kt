package com.lumenopen.lumenbox.app.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.lumenopen.lumenbox.app.R
import com.lumenopen.lumenbox.conversation.*
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.json.*

internal fun JsonElement?.selected() = (this as? JsonArray).orEmpty().map { it.scalar }.toSet()
internal fun Set<String>.toggle(key: String) = if (key in this) this - key else this + key
internal fun Set<String>.asValues() = JsonArray(map { JsonPrimitive(it) })

@Composable
private fun Option(label: String, checked: Boolean, radio: Boolean = false, change: (Boolean) -> Unit) {
    val role = if (radio) Role.RadioButton else Role.Checkbox
    Row(Modifier.fillMaxWidth().toggleable(checked, role = role, onValueChange = change).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (radio) RadioButton(checked, null) else Checkbox(checked, null)
        Text(label)
    }
}

@Composable
internal fun CardInput(node: ShowUiNode, draft: CardDraft, label: String) {
    fun text(key: String) = node.resolve(draft.data, node.props[key]).scalar
    val value = draft.value(node)
    val variant = text("variant")
    when (node.kind) {
        "TextField" -> {
            val password = variant == "obscured"
            val pattern = text("validationRegexp")
            val invalid = pattern.isNotEmpty() && !cardPatternMatches(pattern, value.scalar)
            OutlinedTextField(
                value = value.scalar,
                onValueChange = { draft.edit(node, JsonPrimitive(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(label) },
                isError = invalid,
                singleLine = variant != "longText",
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = when {
                    password -> KeyboardType.Password
                    variant == "number" -> KeyboardType.Decimal
                    else -> KeyboardType.Text
                }),
            )
            if (invalid) Text(stringResource(R.string.card_invalid), color = MaterialTheme.colorScheme.error)
        }
        "CheckBox" -> Option(label, value.scalar.toBoolean()) { draft.edit(node, JsonPrimitive(it)) }
        "ChoicePicker" -> {
            if (label.isNotBlank()) Text(label)
            var query by remember { mutableStateOf("") }
            if (text("filterable").toBoolean()) {
                OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.card_filter)) })
            }
            val multi = variant == "multipleSelection"
            val selected = value.selected()
            for (option in node.props["options"].objects) {
                val key = option["value"].scalar
                val name = node.resolve(draft.data, option["label"]).scalar
                if (name.contains(query, ignoreCase = true)) Option(name, key in selected, radio = !multi) {
                    val next = if (multi) draft.value(node).selected().toggle(key) else setOf(key)
                    draft.edit(node, next.asValues())
                }
            }
        }
        "Slider" -> {
            val low = text("min").toFloatOrNull() ?: 0f
            val high = text("max").toFloatOrNull() ?: 100f
            if (low < high && (high - low).isFinite()) {
                val current = value.scalar.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(low, high) ?: low
                Text(label + "  " + current.toString())
                Slider(current, { draft.edit(node, JsonPrimitive(it)) }, valueRange = low..high)
            }
        }
        "DateTimeInput" -> {
            val context = LocalContext.current
            val time = text("enableTime").toBoolean()
            val date = text("enableDate").toBoolean() || !time
            fun save(result: String) {
                val min = text("min")
                val max = text("max")
                if (result < min || (max.isNotEmpty() && result > max)) {
                    Toast.makeText(context, R.string.card_invalid, Toast.LENGTH_SHORT).show()
                } else draft.edit(node, JsonPrimitive(result))
            }
            fun pickTime(prefix: String) {
                val initial = runCatching { LocalTime.parse(value.scalar.substringAfter('T')) }.getOrNull() ?: LocalTime.now()
                TimePickerDialog(context, { _, hour, minute -> save(prefix + LocalTime.of(hour, minute)) },
                    initial.hour, initial.minute, android.text.format.DateFormat.is24HourFormat(context)).show()
            }
            OutlinedButton({
                if (!date) pickTime("") else {
                    val initial = runCatching { LocalDate.parse(value.scalar.take(10)) }.getOrNull() ?: LocalDate.now()
                    DatePickerDialog(context, { _, year, month, day ->
                        val result = LocalDate.of(year, month + 1, day).toString()
                        if (time) pickTime(result + "T") else save(result)
                    }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
                }
            }) {
                Text(label.ifBlank { stringResource(R.string.card_date_time) } + "  " + value.scalar)
            }
        }
    }
}
