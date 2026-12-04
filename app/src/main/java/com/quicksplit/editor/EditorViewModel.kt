package com.quicksplit.editor

import android.app.Application
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val progress: Float) : ExportState
    data class Done(val uri: Uri) : ExportState
    data class Failed(val message: String) : ExportState
}

@OptIn(UnstableApi::class)
class EditorViewModel(app: Application) : AndroidViewModel(app) {
    val player: ExoPlayer = ExoPlayer.Builder(app).setAudioAttributes(AudioAttributes.DEFAULT, true).build()

    var openedUri: Uri? = null
        private set
    var source by mutableStateOf<SourceInfo?>(null)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var thumbnails by mutableStateOf<Thumbnails?>(null)
        private set

    /** Kept ranges of the source in timeline order. Timeline positions are offsets into their concatenation. */
    var clips by mutableStateOf(emptyList<Clip>())
        private set
    var selected by mutableStateOf<Int?>(null)
        private set
    var playheadUs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var canvas by mutableStateOf(CanvasRatio.ORIGINAL)
    /** Clockwise, on top of the file's own rotation. */
    var rotation by mutableIntStateOf(0)
    var exportState by mutableStateOf<ExportState>(ExportState.Idle)
        private set

    val totalUs get() = clips.sumOf { it.durationUs }
    private val minClipUs get() = source?.frameUs ?: 33_333L

    val canSplit get() = clips.isNotEmpty() && locate(playheadUs).let { (i, offset) ->
        offset >= minClipUs && clips[i].durationUs - offset >= minClipUs
    }
    val canDeleteLeft get() = clips.isNotEmpty() && playheadUs >= minClipUs
    val canDeleteRight get() = clips.isNotEmpty() && totalUs - playheadUs >= minClipUs
    val canDelete get() = selected != null && clips.size > 1

    private var ticker: Job? = null
    private var exportJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                ticker?.cancel()
                if (isPlaying) ticker = viewModelScope.launch {
                    while (true) {
                        playheadUs = playerPositionUs()
                        delay(16)
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) playheadUs = totalUs
            }
        })
    }

    fun open(uri: Uri) {
        openedUri = uri
        loadError = null
        // Start decoding right away; the source details arrive in parallel
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        viewModelScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { readSource(getApplication(), uri) }
                val app = getApplication<Application>()
                thumbnails?.release()
                thumbnails = Thumbnails(app, uri, viewModelScope, (THUMB_HEIGHT_DP * app.resources.displayMetrics.density).toInt(), info.aspect)
                clips = listOf(Clip(0, info.durationUs))
                selected = null
                playheadUs = 0
                canvas = CanvasRatio.ORIGINAL
                rotation = 0
                source = info
            } catch (e: Exception) {
                loadError = e.message ?: "Couldn't open this video"
            }
        }
    }

    /** Maps a timeline position to a clip index and the offset inside it. A cut point belongs to the clip after it. */
    private fun locate(us: Long, list: List<Clip> = clips): Pair<Int, Long> {
        var start = 0L
        list.forEachIndexed { i, clip ->
            if (us < start + clip.durationUs) return i to us - start
            start += clip.durationUs
        }
        return list.lastIndex to list.last().durationUs
    }

    private fun playerPositionUs(): Long {
        val index = player.currentMediaItemIndex.coerceAtMost(clips.lastIndex)
        return (clips.take(index).sumOf { it.durationUs } + player.currentPosition * 1000).coerceIn(0, totalUs)
    }

    fun seekTo(us: Long) {
        if (clips.isEmpty()) return
        playheadUs = us.coerceIn(0, totalUs)
        val (index, offset) = locate(playheadUs)
        player.seekTo(index, offset / 1000)
    }

    /** Scrubbing mode makes the player show frames while seeks are still arriving. */
    fun startScrub() {
        player.pause()
        player.setScrubbingModeEnabled(true)
    }

    fun endScrub() = player.setScrubbingModeEnabled(false)

    fun togglePlay() {
        if (player.isPlaying) return player.pause()
        if (totalUs - playheadUs < minClipUs) seekTo(0)
        player.play()
    }

    fun select(index: Int?) {
        selected = index
    }

    fun split() {
        val (i, offset) = locate(playheadUs)
        val clip = clips[i]
        val at = clip.startUs + offset
        setClips(clips.toMutableList().apply {
            set(i, Clip(clip.startUs, at))
            add(i + 1, Clip(at, clip.endUs))
        }, playheadUs)
    }

    fun deleteSelected() {
        val i = selected ?: return
        setClips(clips.filterIndexed { j, _ -> j != i }, clips.take(i).sumOf { it.durationUs })
    }

    fun deleteLeft() {
        val (i, offset) = locate(playheadUs)
        val clip = clips[i]
        setClips(listOf(Clip(clip.startUs + offset, clip.endUs)) + clips.drop(i + 1), 0)
    }

    fun deleteRight() {
        val (i, offset) = locate(playheadUs)
        val clip = clips[i]
        setClips(clips.take(i) + Clip(clip.startUs, clip.startUs + offset), Long.MAX_VALUE)
    }

    private fun setClips(list: List<Clip>, playhead: Long) {
        val kept = list.filter { it.durationUs >= minClipUs }
        if (kept.isEmpty()) return
        clips = kept
        selected = null
        playheadUs = playhead.coerceIn(0, totalUs)
        val (index, offset) = locate(playheadUs)
        player.setMediaItems(kept.map(::mediaItem), index, offset / 1000)
    }

    private fun mediaItem(clip: Clip): MediaItem {
        val src = source!!
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionUs(clip.startUs)
        if (clip.endUs < src.durationUs) clipping.setEndPositionUs(clip.endUs)
        return MediaItem.Builder().setUri(src.uri).setClippingConfiguration(clipping.build()).build()
    }

    fun export(quality: Quality, frameRate: Int?) {
        val src = source ?: return
        val parts = clips.mergeContiguous()
        val rotation = rotation
        val canvas = canvas
        player.pause()
        exportJob = viewModelScope.launch {
            val app = getApplication<Application>()
            exportState = ExportState.Running(0f)
            val onProgress = { p: Float -> exportState = ExportState.Running(p) }
            var out: Uri? = null
            try {
                val name = src.name.substringBeforeLast('.') + "_edit.mp4"
                out = withContext(Dispatchers.IO) { Gallery.newVideo(app, name) }
                if (quality == Quality.LOSSLESS) {
                    withContext(Dispatchers.IO) {
                        app.contentResolver.openFileDescriptor(out, "rw")!!.use {
                            SmartCut(app, src.uri).export(parts, rotation, it.fileDescriptor, onProgress)
                        }
                    }
                } else {
                    val temp = File(app.cacheDir, "export.mp4")
                    try {
                        reencode(app, src, parts, rotation, canvas, quality, frameRate, temp, onProgress)
                        withContext(Dispatchers.IO) {
                            app.contentResolver.openOutputStream(out)!!.use { output ->
                                temp.inputStream().use { it.copyTo(output, 1 shl 20) }
                            }
                        }
                    } finally {
                        temp.delete()
                    }
                }
                withContext(Dispatchers.IO) { Gallery.publish(app, out) }
                exportState = ExportState.Done(out)
            } catch (e: Throwable) {
                out?.let { withContext(NonCancellable + Dispatchers.IO) { Gallery.discard(app, it) } }
                if (e is CancellationException) {
                    exportState = ExportState.Idle
                    throw e
                }
                exportState = ExportState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun cancelExport() {
        exportJob?.cancel()
    }

    fun dismissExport() {
        exportState = ExportState.Idle
    }

    override fun onCleared() {
        player.release()
        thumbnails?.release()
    }

    companion object {
        const val THUMB_HEIGHT_DP = 56
    }
}
