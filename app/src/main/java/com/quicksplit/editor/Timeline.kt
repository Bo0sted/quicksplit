package com.quicksplit.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

private val RULER_HEIGHT = 18.dp
private val TICK_SPACING = 72.dp
/** Deepest zoom, enough to give every frame of 60 fps video about 30dp. */
private val MAX_ZOOM_PER_SECOND = 1800.dp
private val TICK_STEPS_US = longArrayOf(
    10_000, 20_000, 50_000, 100_000, 200_000, 500_000, 1_000_000, 2_000_000, 5_000_000,
    10_000_000, 15_000_000, 30_000_000, 60_000_000, 120_000_000, 300_000_000, 600_000_000,
)

/**
 * Timeline with a fixed playhead in the middle. Dragging scrubs, pinching zooms around the
 * playhead and tapping a clip selects it.
 */
@Composable
fun Timeline(
    clips: List<Clip>,
    playheadUs: Long,
    selected: Int?,
    thumbnails: Thumbnails?,
    aspect: Float,
    onScrubStart: () -> Unit,
    onScrub: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onSelect: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val totalUs = clips.sumOf { it.durationUs }.coerceAtLeast(1)
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val accent = MaterialTheme.colorScheme.primary
    val labelStyle = TextStyle(color = Color(0xFF9A9A9A), fontSize = 10.sp)

    BoxWithConstraints(modifier.fillMaxWidth().height(RULER_HEIGHT + EditorViewModel.THUMB_HEIGHT_DP.dp + 12.dp)) {
        val widthPx = constraints.maxWidth.toFloat()
        // Pixels per microsecond. Fully zoomed out, the whole edit fits in half the width.
        val minScale = widthPx / 2 / totalUs
        val maxScale = maxOf(minScale, with(density) { MAX_ZOOM_PER_SECOND.toPx() } / 1_000_000f)
        var zoom by remember { mutableFloatStateOf(0f) }
        val scale = (if (zoom == 0f) widthPx / totalUs else zoom).coerceIn(minScale, maxScale)

        val currentScale by rememberUpdatedState(scale)
        val currentPlayhead by rememberUpdatedState(playheadUs)
        val currentTotal by rememberUpdatedState(totalUs)
        val currentClips by rememberUpdatedState(clips)
        val currentSelected by rememberUpdatedState(selected)
        val currentMinScale by rememberUpdatedState(minScale)
        val currentMaxScale by rememberUpdatedState(maxScale)
        val currentOnScrubStart by rememberUpdatedState(onScrubStart)
        val currentOnScrub by rememberUpdatedState(onScrub)
        val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
        val currentOnSelect by rememberUpdatedState(onSelect)

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var s = currentScale
                    var position = currentPlayhead.toDouble()
                    var travel = 0f
                    var dragging = false
                    var pinched = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        val zoomChange = event.calculateZoom()
                        if (zoomChange != 1f) {
                            pinched = true
                            s = (s * zoomChange).coerceIn(currentMinScale, currentMaxScale)
                            zoom = s
                        }
                        val panX = event.calculatePan().x
                        travel += abs(panX)
                        if (!dragging && travel > viewConfiguration.touchSlop) {
                            dragging = true
                            currentOnScrubStart()
                        }
                        if (dragging && panX != 0f) {
                            position = (position - panX / s).coerceIn(0.0, currentTotal.toDouble())
                            currentOnScrub(position.toLong())
                        }
                        event.changes.forEach { it.consume() }
                    }
                    if (dragging) {
                        currentOnScrubEnd()
                    } else if (!pinched) {
                        val t = currentPlayhead + (down.position.x - size.width / 2f) / s
                        var start = 0L
                        val hit = currentClips.indexOfFirst { clip ->
                            (t >= start && t < start + clip.durationUs).also { start += clip.durationUs }
                        }
                        currentOnSelect(if (hit < 0 || hit == currentSelected) null else hit)
                    }
                }
            },
        ) {
            val center = size.width / 2
            val rulerHeight = RULER_HEIGHT.toPx()
            val stripTop = rulerHeight + 4.dp.toPx()
            val stripHeight = EditorViewModel.THUMB_HEIGHT_DP.dp.toPx()
            val leftUs = playheadUs - center / scale
            val rightUs = playheadUs + center / scale

            // Ruler
            val step = TICK_STEPS_US.firstOrNull { it * scale >= TICK_SPACING.toPx() } ?: TICK_STEPS_US.last()
            var tick = maxOf(0L, ceil(leftUs / step).toLong() * step)
            while (tick <= minOf(rightUs.toLong(), totalUs)) {
                val x = center + (tick - playheadUs) * scale
                drawLine(Color(0xFF5A5A5A), Offset(x, rulerHeight - 6.dp.toPx()), Offset(x, rulerHeight), 1.dp.toPx())
                val label = formatTime(tick).let { if (step >= 1_000_000) it.substringBefore('.') else it }
                drawText(textMeasurer, label, Offset(x + 3.dp.toPx(), 0f), labelStyle)
                tick += step
            }

            // Clips with thumbnails
            val version = thumbnails?.version
            val tileWidth = stripHeight * aspect
            val gap = 1.dp.toPx()
            var clipStart = 0L
            clips.forEachIndexed { index, clip ->
                val x0 = center + (clipStart - playheadUs) * scale
                val x1 = x0 + clip.durationUs * scale
                clipStart += clip.durationUs
                if (x1 < 0 || x0 > size.width) return@forEachIndexed
                clipRect(maxOf(x0 + gap, 0f), stripTop, minOf(x1 - gap, size.width), stripTop + stripHeight) {
                    drawRect(Color(0xFF2A2A2A), Offset(x0, stripTop), Size(x1 - x0, stripHeight))
                    if (thumbnails != null && version != null) {
                        var k = floor(maxOf(0f, -x0) / tileWidth).toInt()
                        while (x0 + k * tileWidth < minOf(x1, size.width)) {
                            val tileX = x0 + k * tileWidth
                            val sourceUs = clip.startUs + ((k * tileWidth + tileWidth / 2) / scale).toLong()
                            // Whole seconds keep the cache useful across zoom levels; thumbnails are keyframes anyway
                            val key = (sourceUs.coerceAtMost(clip.endUs - 1) + 500_000) / 1_000_000 * 1_000_000
                            thumbnails[key]?.let {
                                drawImage(
                                    it,
                                    dstOffset = IntOffset(tileX.toInt(), stripTop.toInt()),
                                    dstSize = IntSize(ceil(tileWidth).toInt(), stripHeight.toInt()),
                                )
                            }
                            k++
                        }
                    }
                }
                if (index == selected) {
                    drawRoundRect(
                        accent,
                        Offset(x0 + gap, stripTop),
                        Size(x1 - x0 - 2 * gap, stripHeight),
                        CornerRadius(4.dp.toPx()),
                        style = Stroke(3.dp.toPx()),
                    )
                }
            }

            // Playhead
            drawLine(Color.White, Offset(center, 0f), Offset(center, size.height), 2.dp.toPx())
        }
    }
}
