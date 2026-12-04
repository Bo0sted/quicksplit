package com.quicksplit.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Loads timeline thumbnails on demand, newest request first, keeping a bounded cache. */
class Thumbnails(context: Context, uri: Uri, scope: CoroutineScope, private val heightPx: Int, aspect: Float) {
    private val widthPx = (heightPx * aspect).toInt().coerceAtLeast(1)
    private val pending = ArrayDeque<Long>()
    private val requested = HashSet<Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    private val cache = object : LruCache<Long, ImageBitmap>(32 shl 20) {
        override fun sizeOf(key: Long, value: ImageBitmap) = value.width * value.height * 2

        override fun entryRemoved(evicted: Boolean, key: Long, oldValue: ImageBitmap, newValue: ImageBitmap?) {
            if (evicted) synchronized(pending) { requested.remove(key) }
        }
    }

    /** Bumped when a thumbnail arrives so the timeline redraws. */
    var version by mutableIntStateOf(0)
        private set

    private val worker = scope.launch(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val params = MediaMetadataRetriever.BitmapParams().apply { preferredConfig = Bitmap.Config.RGB_565 }
            for (signal in wake) {
                while (true) {
                    val timeUs = synchronized(pending) { pending.removeLastOrNull() } ?: break
                    val frame = retriever.getScaledFrameAtTime(
                        timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, widthPx, heightPx, params,
                    ) ?: continue
                    cache.put(timeUs, frame.asImageBitmap())
                    version++
                }
            }
        } catch (_: Exception) {
            // Thumbnails are cosmetic; the timeline still works without them
        } finally {
            retriever.release()
        }
    }

    /** Returns the thumbnail for a source time, queueing it if it isn't loaded yet. */
    operator fun get(timeUs: Long): ImageBitmap? {
        cache.get(timeUs)?.let { return it }
        synchronized(pending) {
            if (requested.add(timeUs)) {
                pending.addLast(timeUs)
                // Drop requests that scrolled out of view long ago
                if (pending.size > MAX_PENDING) requested.remove(pending.removeFirst())
            }
        }
        wake.trySend(Unit)
        return null
    }

    fun release() = worker.cancel()

    private companion object {
        const val MAX_PENDING = 48
    }
}
