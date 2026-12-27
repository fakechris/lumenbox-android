package com.lumenopen.lumenbox.conversation

import kotlinx.serialization.json.*

data class ShowUiEvent(val name: String, val context: JsonObject? = null) {
    val clientMessageId by lazy { "card_${java.util.UUID.randomUUID()}" }
}

val JsonElement?.scalar: String get() = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
val JsonElement?.objects: List<JsonObject> get() = (this as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

/** A bounded expansion of the v0.9 ID graph. Relative bindings in a template use its row as root. */
class ShowUiNode(
    val props: JsonObject,
    val children: List<ShowUiNode>,
    private val base: String,
) {
    val kind = props["component"].scalar
    fun path(key: String): String? = (props[key] as? JsonObject)?.get("path")?.scalar
        ?.let { absolute(base, it) }

    fun resolve(data: JsonElement, expression: JsonElement?): JsonElement? {
        if (expression !is JsonObject) return expression
        val path = expression["path"]
        if (path != null) return data.readCardPath(absolute(base, path.scalar))
        if ("call" in expression) return evaluate(expression) { resolve(data, it) }
        return expression
    }

    fun event(data: JsonElement, key: String = "action"): ShowUiEvent? {
        val action = props[key]
        val event = (action as? JsonObject)?.get("event") as? JsonObject ?: action as? JsonObject
        val name = when {
            event != null -> (event["name"] ?: event["type"]).scalar
            action != null -> action.scalar
            key == "onApprove" -> "approve"
            key == "onReject" -> "reject"
            else -> ""
        }
        if (name.isBlank()) return null
        // Never submit the model itself unless the event explicitly binds to its root.
        val context = (event?.get("context") as? JsonObject)?.mapValues { (_, value) ->
            resolve(data, value) ?: JsonNull
        }
        return ShowUiEvent(name, context?.let(::JsonObject))
    }
}

class ShowUiSurface(val root: ShowUiNode, val data: JsonElement) {
    internal fun searchableText() = buildString {
        fun visit(node: ShowUiNode) {
            for (field in listOf("title", "text", "label", "caption", "detail", "approveLabel", "rejectLabel")) {
                node.resolve(data, node.props[field]).scalar.takeIf { it.isNotEmpty() }?.let { append(' ').append(it) }
            }
            node.children.forEach(::visit)
        }
        visit(root)
    }
}

fun ShowUiCard.surface(): ShowUiSurface? {
    val source = body?.takeUnless { closed || it.isBlank() } ?: return null
    return runCatching {
        val messages = Json.parseToJsonElement(source) as JsonArray
        val nodes = mutableMapOf<String, JsonObject>()
        var model: JsonElement = JsonObject(emptyMap())
        for (message in messages.objects) {
            require(message["version"].scalar == "v0.9")
            fun part(key: String) = (message[key] as? JsonObject)?.also {
                require(it["surfaceId"].scalar == cardId)
            }
            if (part("deleteSurface") != null || part("createSurface") != null) {
                nodes.clear()
                model = JsonObject(emptyMap())
            }
            for (component in part("updateComponents")?.get("components").objects) {
                nodes[component["id"].scalar] = component
            }
            part("updateDataModel")?.let { model = model.withValue(it["path"].scalar, it["value"]) }
        }
        var remaining = 512
        fun expand(id: String, base: String, depth: Int): ShowUiNode {
            require(depth <= 24 && remaining-- > 0)
            val props = nodes.getValue(id)
            fun child(ref: JsonElement?) = expand(ref.scalar, base, depth + 1)
            val children = when (props["component"].scalar) {
                "Column", "Row", "List" -> when (val refs = props["children"]) {
                    is JsonArray -> refs.map(::child)
                    is JsonObject -> {
                        val path = absolute(base, refs["path"].scalar)
                        (model.readCardPath(path) as? JsonArray).orEmpty().indices.map {
                            expand(refs["componentId"].scalar, path.trimEnd('/') + "/" + it, depth + 1)
                        }
                    }
                    else -> emptyList()
                }
                "Tabs" -> props["tabs"].objects.map { child(it["child"]) }
                "Card", "Button" -> listOf(child(props["child"]))
                "Modal" -> listOf(child(props["trigger"]), child(props["content"]))
                else -> emptyList()
            }
            return ShowUiNode(props, children, base)
        }
        ShowUiSurface(expand("root", "", 0), model)
    }.getOrNull()
}

private fun absolute(base: String, path: String) = if (path.startsWith('/')) path else "$base/$path"

private fun segments(path: String) = path.split('/').filter { it.isNotEmpty() }
    .map { it.replace("~1", "/").replace("~0", "~") }

fun JsonElement.readCardPath(path: String): JsonElement? = segments(path).fold(this as JsonElement?) { node, key ->
    when (node) {
        is JsonObject -> node[key]
        is JsonArray -> key.toIntOrNull()?.let(node::getOrNull)
        else -> null
    }
}

fun JsonElement.withValue(path: String, value: JsonElement?): JsonElement {
    val parts = segments(path)
    if (parts.size > 48) return this
    fun update(current: JsonElement?, index: Int): JsonElement? {
        if (index == parts.size) return value
        val key = parts[index]
        if (current is JsonArray) {
            val position = key.toIntOrNull()?.takeIf { it in current.indices } ?: return current
            val copy = current.toMutableList()
            val next = update(copy[position], index + 1)
            if (next == null) copy.removeAt(position) else copy[position] = next
            return JsonArray(copy)
        }
        val copy = (current as? JsonObject).orEmpty().toMutableMap()
        val next = update(copy[key], index + 1)
        if (next == null) copy.remove(key) else copy[key] = next
        return JsonObject(copy)
    }
    return update(this, 0) ?: JsonObject(emptyMap())
}

data class CardReceipt(val cardId: String, val title: String, val label: String)

private val actionLine = Regex("""\[Action "([^"]+)" on card ([^\s:\]]+)(?:: (.*))?\]""")

// The phone API includes the host action line as person text. Match only complete lines
// with a sent ID and a preceding card declaring this event. Never rewrite stored messages.
fun cardReceipts(messages: List<CommittedMessage>): Map<String, CardReceipt> {
    val cards = mutableMapOf<String, ShowUiCard>()
    val receipts = mutableMapOf<String, CardReceipt>()
    for (message in messages) {
        message.cards.forEach { cards[it.cardId] = it }
        if (message.kind != "person" || message.sentIds.isEmpty() || message.pendingSend) continue
        val (name, id, raw) = actionLine.matchEntire(message.text)?.destructured ?: continue
        val card = cards[id] ?: continue
        val surface = card.surface() ?: continue
        if (raw.isNotEmpty() && runCatching { Json.parseToJsonElement(raw) }.getOrNull() !is JsonObject) continue
        fun label(node: ShowUiNode): String? {
            fun text(item: ShowUiNode, key: String) = item.resolve(surface.data, item.props[key]).scalar
            when (node.kind) {
                "Approve" -> for (key in listOf("onApprove", "onReject")) {
                    if (node.event(surface.data, key)?.name == name) {
                        return text(node, if (key == "onApprove") "approveLabel" else "rejectLabel").ifBlank { name }
                    }
                }
                "Button" -> if (node.event(surface.data)?.name == name) {
                    return text(node.children.single(), "text").ifBlank { name }
                }
            }
            return node.children.firstNotNullOfOrNull(::label)
        }
        val caption = label(surface.root) ?: continue
        receipts[message.id] = CardReceipt(id, card.title.ifBlank { id }, caption)
    }
    return receipts
}
