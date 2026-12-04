package com.quicksplit.editor

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns

/** A kept range of the source video, in source microseconds. */
data class Clip(val startUs: Long, val endUs: Long) {
    val durationUs get() = endUs - startUs
}

/** Joins clips that continue each other in the source, so exports don't cut where nothing was removed. */
fun List<Clip>.mergeContiguous(): List<Clip> = fold(mutableListOf()) { merged, clip ->
    val last = merged.lastOrNull()
    if (last != null && last.endUs == clip.startUs) merged[merged.lastIndex] = Clip(last.startUs, clip.endUs)
    else merged += clip
    merged
}

enum class CanvasRatio(val label: String, val ratio: Float?) {
    ORIGINAL("Original", null),
    PORTRAIT("9:16", 9f / 16f),
    LANDSCAPE("16:9", 16f / 9f),
    SQUARE("1:1", 1f),
    PORTRAIT_4_5("4:5", 4f / 5f),
}

enum class Quality(val label: String, val shortSide: Int?) {
    LOSSLESS("Lossless", null),
    FULL("Full resolution", null),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480),
}

class SourceInfo(
    val uri: Uri,
    val name: String,
    val durationUs: Long,
    /** Display size with the file's own rotation applied. */
    val width: Int,
    val height: Int,
    val frameRate: Float,
    val hasAudio: Boolean,
) {
    val aspect get() = width.toFloat() / height
    val shortSide get() = minOf(width, height)
    val frameUs get() = (1_000_000 / frameRate).toLong()
}

fun readSource(context: Context, uri: Uri): SourceInfo {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        val format = formats.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            ?: error("This file has no video track")
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val quarterTurn = format.getInteger(MediaFormat.KEY_ROTATION, 0) % 180 != 0
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: "video.mp4"
        return SourceInfo(
            uri = uri,
            name = name,
            durationUs = format.getLong(MediaFormat.KEY_DURATION),
            width = if (quarterTurn) height else width,
            height = if (quarterTurn) width else height,
            frameRate = format.getNumber(MediaFormat.KEY_FRAME_RATE, 30).toFloat(),
            hasAudio = formats.any { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true },
        )
    } finally {
        extractor.release()
    }
}

fun formatTime(us: Long): String {
    val cs = us / 10_000
    return "%d:%02d.%02d".format(cs / 6000, cs / 100 % 60, cs % 100)
}
