package io.github.gap19.demic.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Stable
class ZoomPanState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var containerSize by mutableStateOf(IntSize.Zero)

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    fun clamp(candidate: Offset, forScale: Float = scale): Offset {
        val maxX = (forScale - 1f) * containerSize.width / 2f
        val maxY = (forScale - 1f) * containerSize.height / 2f
        return Offset(candidate.x.coerceIn(-maxX, maxX), candidate.y.coerceIn(-maxY, maxY))
    }
}

@Composable
fun rememberZoomPanState(key: Any?): ZoomPanState = remember(key) { ZoomPanState() }

/**
 * Pinch to zoom with bounded panning. When not zoomed, a horizontal swipe reports a
 * direction (+1 next, -1 previous) instead of panning.
 */
fun Modifier.zoomPan(
    state: ZoomPanState,
    maxScale: Float = 5f,
    onHorizontalSwipe: ((direction: Int) -> Unit)? = null
): Modifier = this
    .onSizeChanged { state.containerSize = it }
    .pointerInput(state, onHorizontalSwipe) {
        val swipeThreshold = 72.dp.toPx()
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var dragX = 0f
            var dragY = 0f
            var multiTouch = false
            do {
                val event = awaitPointerEvent()
                if (event.changes.size > 1) multiTouch = true
                val zoom = event.calculateZoom()
                val pan = event.calculatePan()
                if (multiTouch || state.scale > 1.02f) {
                    val newScale = (state.scale * zoom).coerceIn(1f, maxScale)
                    state.scale = newScale
                    state.offset = if (newScale <= 1.02f) Offset.Zero else state.clamp(state.offset + pan, newScale)
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                } else {
                    dragX += pan.x
                    dragY += pan.y
                }
            } while (event.changes.any { it.pressed })
            if (!multiTouch && state.scale <= 1.02f && onHorizontalSwipe != null &&
                abs(dragX) > swipeThreshold && abs(dragX) > abs(dragY) * 1.3f
            ) {
                onHorizontalSwipe(if (dragX < 0) 1 else -1)
            }
        }
    }

/** Blocks touches from reaching composables drawn underneath an overlay. */
fun Modifier.blockUnderlyingTouches(): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        do {
            val event = awaitPointerEvent()
        } while (event.changes.any { it.pressed })
    }
}
