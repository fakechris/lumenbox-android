package com.lumenopen.lumenbox.app.ui

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

/** Keep the high-water mark only while streaming, and only for the current text metrics. */
@Composable
internal fun streamingHeightFloor(turnId: String, text: String): Modifier {
    val floor = remember(turnId, LocalDensity.current) { HeightFloor() }
    return Modifier.layout { measurable, constraints ->
        val child = measurable.measure(constraints)
        val height = floor.measure(text, constraints.maxWidth, child.height)
        layout(child.width, height.coerceAtMost(constraints.maxHeight)) { child.placeRelative(0, 0) }
    }
}

private class HeightFloor {
    private var previous = ""
    private var width = -1
    private var peak = 0

    fun measure(text: String, maxWidth: Int, height: Int): Int {
        if (width != maxWidth || !text.startsWith(previous)) peak = 0
        width = maxWidth
        previous = text
        peak = maxOf(peak, height)
        return peak
    }
}

/** The saved row has different time, attribution and process headers. Preserve the body,
 * not the row's top, when the reader is inside the draft at handoff. */
internal class StreamingReadingAnchor {
    private var source: String? = null
    private var top = 0f

    private var row = -1
    private var offset = 0
    private var pending = false

    fun prepare(state: LazyListState, index: Int, saved: String, suffix: String?) {
        val draft = source ?: return
        if (pending || row != index || saved.isEmpty()) return
        val split = suffix != null && draft.startsWith(saved) && suffix.startsWith(draft.removePrefix(saved))
        if (!saved.startsWith(draft) && !split) return
        pending = true
        // The live key moves down one row when only a prefix has been persisted.
        if (suffix != null && !state.isScrollInProgress) state.requestScrollToItem(index, offset)
    }

    fun record(state: LazyListState, index: Int, text: String, y: Float) {
        if (pending && state.firstVisibleItemIndex == row) return
        pending = false
        row = index
        offset = state.firstVisibleItemScrollOffset
        source = text.takeIf { state.firstVisibleItemIndex == index }
        top = y
    }

    fun restore(state: LazyListState, index: Int, y: Float, defer: (Int) -> Unit) {
        if (!pending || index != row) return
        pending = false
        source = null
        if (state.firstVisibleItemIndex != index) return
        val delta = (y - top).roundToInt()
        if (delta == 0) return
        if (state.isScrollInProgress) defer(delta)
        else state.requestScrollToItem(index, (state.firstVisibleItemScrollOffset + delta).coerceAtLeast(0))
    }

    suspend fun compensateAfterGesture(state: LazyListState, index: Int, delta: Int) {
        snapshotFlow { state.isScrollInProgress }.first { !it }
        if (state.firstVisibleItemIndex == index) state.scrollBy(delta.toFloat())
    }
}
