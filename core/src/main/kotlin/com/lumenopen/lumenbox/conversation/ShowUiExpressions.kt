package com.lumenopen.lumenbox.conversation

import com.google.re2j.Pattern
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Currency
import kotlinx.serialization.json.*

// Card patterns come from a model. Do not run a backtracking regex on the UI thread.
fun cardPatternMatches(pattern: String, value: String): Boolean = runCatching {
    pattern.length <= 512 && Pattern.compile(pattern).matcher(value).find()
}.getOrDefault(false)

private val placeholder = Regex("""\$\{([^{}]+)}""")

internal fun evaluate(call: JsonObject, resolve: (JsonElement?) -> JsonElement?): JsonElement {
    val args = call["args"] as? JsonObject ?: return JsonNull
    fun arg(key: String) = resolve(args[key]).scalar
    val value = resolve(args["value"])
    val text = value.scalar
    val function = call["call"].scalar
    fun within(n: Double) = n >= (arg("min").toDoubleOrNull() ?: Double.NEGATIVE_INFINITY) &&
        n <= (arg("max").toDoubleOrNull() ?: Double.POSITIVE_INFINITY)
    return when (function) {
        "required" -> JsonPrimitive(if (value is JsonArray) value.isNotEmpty() else text.isNotBlank())
        "email" -> JsonPrimitive(cardPatternMatches("""^[^@\s]+@[^@\s]+\.[^@\s]+$""", text))
        "regex" -> JsonPrimitive(cardPatternMatches(arg("pattern"), text))
        "numeric" -> JsonPrimitive(text.toDoubleOrNull()?.let(::within) == true)
        "length" -> JsonPrimitive(within((if (value is JsonArray) value.size else text.length).toDouble()))
        "not" -> JsonPrimitive(!text.toBoolean())
        "and", "or" -> {
            val values = (resolve(args["values"]) as? JsonArray).orEmpty().map { resolve(it).scalar.toBoolean() }
            JsonPrimitive(if (function == "and") values.all { it } else values.any { it })
        }
        "formatString" -> JsonPrimitive(placeholder.replace(text) {
            resolve(buildJsonObject { put("path", it.groupValues[1]) }).scalar
        })
        "formatDate" -> JsonPrimitive(runCatching {
            val format = DateTimeFormatter.ofPattern(arg("format").take(100))
            val date = runCatching { OffsetDateTime.parse(text) }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text) }.getOrNull() ?: LocalDate.parse(text)
            format.format(date)
        }.getOrDefault(text))
        "formatNumber", "formatCurrency" -> JsonPrimitive(runCatching {
            val format = if (function == "formatCurrency") NumberFormat.getCurrencyInstance().apply {
                currency = Currency.getInstance(arg("currency"))
            } else NumberFormat.getNumberInstance()
            arg("decimals").toIntOrNull()?.coerceIn(0, 12)?.let {
                format.minimumFractionDigits = it
                format.maximumFractionDigits = it
            }
            format.isGroupingUsed = arg("grouping") != "false"
            format.format(text.toDouble())
        }.getOrDefault(text))
        "pluralize" -> {
            val form = when (text.toDoubleOrNull()) {
                0.0 -> "zero"
                1.0 -> "one"
                2.0 -> "two"
                else -> "other"
            }
            JsonPrimitive(arg(if (form in args) form else "other"))
        }
        else -> JsonNull
    }
}
