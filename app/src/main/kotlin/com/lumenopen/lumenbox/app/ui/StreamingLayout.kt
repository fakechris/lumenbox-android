package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt

/** Keep the high-water mark only while streaming, and only for the current text metrics. */
@Composable
internal fun streamingHeightFloor(turnId: String): Modifier = remember(turnId, LocalDensity.current) {
    var width = -1
    var peak = 0
    Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        if (width != constraints.maxWidth) {
            width = constraints.maxWidth
            peak = 0
        }
        peak = maxOf(peak, child.height)
        layout(child.width, peak.coerceAtMost(constraints.maxHeight)) { child.placeRelative(0, 0) }
    }
}

/** The saved row has different time, attribution and process headers. Preserve the body,
 * not the row's top, when the reader is inside the draft at handoff. */
internal class StreamingReadingAnchor {
    private var source: String? = null
    private var top = 0f

    fun record(state: LazyListState, index: Int, text: String, y: Float) {
        source = text.takeIf { state.firstVisibleItemIndex == index }
        top = y
    }

    fun restore(state: LazyListState, index: Int, text: String, y: Float) {
        val draft = source ?: return
        source = null
        if (state.firstVisibleItemIndex != index || state.isScrollInProgress || !text.startsWith(draft)) return
        val delta = (y - top).roundToInt()
        if (delta != 0) state.requestScrollToItem(index, (state.firstVisibleItemScrollOffset + delta).coerceAtLeast(0))
    }
}
