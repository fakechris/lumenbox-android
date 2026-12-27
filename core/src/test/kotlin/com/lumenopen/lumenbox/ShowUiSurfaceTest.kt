package com.lumenopen.lumenbox

import com.lumenopen.lumenbox.conversation.*
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ShowUiSurfaceTest {
    private fun card(components: String, id: String = "demo") = ShowUiCard(id, "", """
        [
          {"version":"v0.9","updateComponents":{"surfaceId":"demo","components":[$components]}},
          {"version":"v0.9","updateDataModel":{"surfaceId":"demo","path":"/","value":{"rows":[{"title":"A"}],"unused":"private"}}},
          {"version":"v0.9","updateDataModel":{"surfaceId":"demo","path":"/rows/0/title","value":"B"}}
        ]
    """)

    @Test
    fun templateEventResolvesOnlyDeclaredFieldsAtPressTime() {
        val view = card("""
            {"id":"root","component":"List","children":{"componentId":"button","path":"/rows"}},
            {"id":"button","component":"Button","child":"label","action":{"event":{"name":"go","context":{
              "title":{"path":"title"},"enabled":{"path":"/enabled"},"count":2
            }}}},
            {"id":"label","component":"Text","text":{"path":"title"}}
        """).surface()!!
        val button = view.root.children.single()
        assertEquals("B", button.children.single().resolve(view.data, button.children.single().props["text"]).scalar)
        val edited = view.data.withValue("/rows/0/title", JsonPrimitive("C")).withValue("/enabled", JsonPrimitive(true))
        assertEquals(ShowUiEvent("go", Json.parseToJsonElement("""{"title":"C","enabled":true,"count":2}""").jsonObject), button.event(edited))
    }

    @Test
    fun invalidGraphsAndForeignSurfacesDoNotOfferActions() {
        val root = """{"id":"root","component":"Approve"}"""
        assertNull(card(root, "other").surface())
        assertNull(card(root).copy(closed = true).surface())
        assertNull(card(root).copy(body = "not-json").surface())
        assertNull(card("""{"id":"root","component":"Card","child":"root"}""").surface())
        assertNull(card("""{"id":"root","component":"Button","child":"missing"}""").surface())
        val view = card(root).surface()!!
        assertEquals(ShowUiEvent("reject"), view.root.event(view.data, "onReject"))
    }
}
