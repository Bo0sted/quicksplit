package com.quicksplit.editor

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/** Re-encoded export for canvas, resolution and frame rate changes. Must be called on the main thread. */
@OptIn(UnstableApi::class)
suspend fun reencode(
    context: Context,
    source: SourceInfo,
    clips: List<Clip>,
    rotation: Int,
    canvas: CanvasRatio,
    quality: Quality,
    frameRate: Int?,
    out: File,
    onProgress: (Float) -> Unit,
) {
    val videoAspect = if (rotation % 180 != 0) 1 / source.aspect else source.aspect
    val aspect = canvas.ratio ?: videoAspect
    val shortSide = minOf(quality.shortSide ?: source.shortSide, source.shortSide)
    val (width, height) = if (aspect >= 1) shortSide * aspect to shortSide.toFloat() else shortSide.toFloat() to shortSide / aspect
    val videoEffects = buildList {
        // Media3 rotates counterclockwise
        if (rotation != 0) add(ScaleAndRotateTransformation.Builder().setRotationDegrees(360f - rotation).build())
        if (frameRate != null) add(FrameDropEffect.createDefaultFrameDropEffect(frameRate.toFloat()))
        add(Presentation.createForWidthAndHeight(even(width), even(height), Presentation.LAYOUT_SCALE_TO_FIT))
    }
    val items = clips.map { clip ->
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionUs(clip.startUs)
        if (clip.endUs < source.durationUs) clipping.setEndPositionUs(clip.endUs)
        val item = MediaItem.Builder().setUri(source.uri).setClippingConfiguration(clipping.build()).build()
        EditedMediaItem.Builder(item).setEffects(Effects(emptyList(), videoEffects)).build()
    }

    val done = CompletableDeferred<Unit>()
    val transformer = Transformer.Builder(context)
        .addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                done.complete(Unit)
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                done.completeExceptionally(exportException)
            }
        })
        .build()
    val sequence = if (source.hasAudio) EditedMediaItemSequence.withAudioAndVideoFrom(items) else EditedMediaItemSequence.withVideoFrom(items)
    transformer.start(Composition.Builder(sequence).build(), out.path)

    val progress = ProgressHolder()
    try {
        while (!done.isCompleted) {
            if (transformer.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(progress.progress / 100f)
            delay(100)
        }
        done.await()
    } finally {
        if (!done.isCompleted) transformer.cancel()
    }
}

private fun even(size: Float) = size.roundToInt() / 2 * 2
