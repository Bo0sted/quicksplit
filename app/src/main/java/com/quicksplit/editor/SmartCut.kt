package com.quicksplit.editor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Lossless export. Samples are copied straight from the source. When a clip starts between
 * keyframes, only the frames up to the next keyframe are re-encoded and the rest is copied
 * (smart cut). If that isn't possible, the clip starts at the previous keyframe instead.
 *
 * The re-encoded frames carry the encoder's parameter sets in band, and the first copied keyframe
 * after them carries the source's again, so decoders switch back for the copied part.
 */
class SmartCut(private val context: Context, private val uri: Uri) {

    private class Sample(val data: ByteArray, val timeUs: Long, val flags: Int)

    suspend fun export(clips: List<Clip>, extraRotation: Int, out: FileDescriptor, onProgress: (Float) -> Unit) {
        val video = MediaExtractor()
        val audio = MediaExtractor()
        val muxer = MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            video.setDataSource(context, uri, null)
            audio.setDataSource(context, uri, null)
            val videoTrack = video.findTrack("video/") ?: error("This file has no video track")
            val audioTrack = audio.findTrack("audio/")
            video.selectTrack(videoTrack)
            audioTrack?.let(audio::selectTrack)
            val format = video.getTrackFormat(videoTrack)
            val canEncode = canEncodeHead(format)
            val sourceConfig = codecConfig(format)

            muxer.setOrientationHint((format.getInteger(MediaFormat.KEY_ROTATION, 0) + extraRotation) % 360)
            val videoOut = muxer.addTrack(MediaFormat(format).apply { removeKey(MediaFormat.KEY_ROTATION) })
            val audioOut = audioTrack?.let { muxer.addTrack(audio.getTrackFormat(it)) }
            muxer.start()

            var buffer = ByteBuffer.allocateDirect(
                maxOf(format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 8 shl 20) + sourceConfig.size,
            )
            val info = MediaCodec.BufferInfo()
            val totalUs = clips.sumOf { it.durationUs }
            var offsetUs = 0L
            var reported = 0f
            // Set after re-encoded frames, whose parameter sets stay active until the source's are resent
            var prefix: ByteArray? = null

            for (clip in clips) {
                var start = clip.startUs
                val end = clip.endUs

                // Keyframes around the cut and the first frame shown at or after it
                video.seekTo(start, MediaExtractor.SEEK_TO_NEXT_SYNC)
                val nextKey = video.sampleTime.takeIf { it >= 0 } ?: Long.MAX_VALUE
                video.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val prevKey = video.sampleTime
                var first = nextKey
                while (video.sampleTime in 0 until nextKey) {
                    if (video.sampleTime >= start) first = minOf(first, video.sampleTime)
                    video.advance()
                }

                var head = emptyList<Sample>()
                var copyFrom = minOf(first, end)
                if (first in (prevKey + 1) until minOf(nextKey, end)) {
                    val encoded = if (canEncode) {
                        runCatching { encodeHead(video, format, prevKey, first, minOf(nextKey, end), nextKey) }.getOrNull()
                    } else {
                        null
                    }
                    if (encoded != null) {
                        head = encoded
                        copyFrom = minOf(nextKey, end)
                    } else {
                        start = prevKey
                        copyFrom = prevKey
                    }
                }

                var h = 0
                if (head.isNotEmpty()) prefix = sourceConfig
                video.seekTo(copyFrom, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                audio.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // Skip leading frames of an open GOP and audio before the cut
                    if (h >= head.size) while (video.sampleTime in 0 until copyFrom) video.advance()
                    while (audio.sampleTime in 0 until start) audio.advance()
                    val videoUs = if (h < head.size) head[h].timeUs else video.sampleTime.takeIf { it in 0 until end } ?: Long.MAX_VALUE
                    val audioUs = audio.sampleTime.takeIf { audioOut != null && it in 0 until end } ?: Long.MAX_VALUE
                    if (videoUs == Long.MAX_VALUE && audioUs == Long.MAX_VALUE) break

                    if (videoUs <= audioUs) {
                        if (h < head.size) {
                            val sample = head[h++]
                            if (sample.data.size > buffer.capacity()) buffer = ByteBuffer.allocateDirect(sample.data.size)
                            buffer.clear()
                            buffer.put(sample.data)
                            info.set(0, sample.data.size, offsetUs + sample.timeUs - start, sample.flags)
                        } else {
                            val pre = prefix ?: EMPTY
                            prefix = null
                            buffer.clear()
                            buffer.put(pre)
                            val size = video.readSampleData(buffer, pre.size)
                            info.set(0, pre.size + size, offsetUs + videoUs - start, video.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC)
                            video.advance()
                        }
                        muxer.writeSampleData(videoOut, buffer, info)
                    } else {
                        buffer.clear()
                        val size = audio.readSampleData(buffer, 0)
                        info.set(0, size, offsetUs + audioUs - start, audio.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC)
                        muxer.writeSampleData(audioOut!!, buffer, info)
                        audio.advance()
                    }

                    val progress = (offsetUs + minOf(videoUs, audioUs) - start).toFloat() / totalUs
                    if (progress - reported >= 0.01f) {
                        reported = progress
                        onProgress(progress)
                    }
                }
                offsetUs += end - start
            }
            muxer.stop()
        } finally {
            runCatching { muxer.release() }
            video.release()
            audio.release()
        }
    }

    /**
     * Re-encodes the frames shown in [from, until), decoding from [prevKey]. Returns null when the
     * result can't be trusted, so the caller falls back to cutting at the keyframe.
     */
    private fun encodeHead(extractor: MediaExtractor, format: MediaFormat, prevKey: Long, from: Long, until: Long, nextKey: Long): List<Sample>? {
        // Files with very sparse keyframes would turn this into a full re-encode held in memory
        if (until - from > MAX_HEAD_US) return null
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val frameRate = format.getNumber(MediaFormat.KEY_FRAME_RATE, 30).toFloat()
        val encoderFormat = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatSurface)
            // Generous bitrate since these few frames sit next to camera quality footage
            setInteger(MediaFormat.KEY_BIT_RATE, (width * height * frameRate * 0.3f).toInt().coerceIn(2_000_000, 150_000_000))
            setFloat(MediaFormat.KEY_FRAME_RATE, frameRate)
            // Only the first frame should be a keyframe
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 60)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }

        val encoder = MediaCodec.createEncoderByType(mime)
        var decoder: MediaCodec? = null
        var surface: Surface? = null
        try {
            // Matching the source profile keeps the switch between parameter sets small
            val matched = format.containsKey(MediaFormat.KEY_PROFILE) && runCatching {
                encoder.configure(MediaFormat(encoderFormat).apply {
                    setInteger(MediaFormat.KEY_PROFILE, format.getInteger(MediaFormat.KEY_PROFILE))
                    if (format.containsKey(MediaFormat.KEY_LEVEL)) setInteger(MediaFormat.KEY_LEVEL, format.getInteger(MediaFormat.KEY_LEVEL))
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }.isSuccess
            if (!matched) {
                encoder.reset()
                encoder.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            surface = encoder.createInputSurface()
            encoder.start()

            decoder = MediaCodec.createDecoderByType(mime)
            decoder.configure(MediaFormat(format).apply {
                // Frames go to the encoder in stored orientation; the muxer keeps the rotation flag
                setInteger(MediaFormat.KEY_ROTATION, 0)
                setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
            }, surface, null, 0)
            decoder.start()

            extractor.seekTo(prevKey, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
            val renderedUs = ArrayList<Long>()
            val encoded = ArrayList<ByteArray>()
            var keyFlags = 0
            var config: ByteArray? = null
            var inputDone = false
            var decoderDone = false
            val deadline = SystemClock.elapsedRealtime() + 20_000

            while (true) {
                if (SystemClock.elapsedRealtime() > deadline) return null
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(0)
                    if (index >= 0) {
                        val t = extractor.sampleTime
                        if (t < 0 || t >= nextKey) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                            decoder.queueInputBuffer(index, 0, size, t, 0)
                            extractor.advance()
                        }
                    }
                }
                if (!decoderDone) {
                    val index = decoder.dequeueOutputBuffer(decoderInfo, 5_000)
                    if (index >= 0) {
                        val eos = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val render = !eos && decoderInfo.size > 0 && decoderInfo.presentationTimeUs in from until until
                        decoder.releaseOutputBuffer(index, render)
                        if (render) renderedUs += decoderInfo.presentationTimeUs
                        if (eos) {
                            encoder.signalEndOfInputStream()
                            decoderDone = true
                        }
                    }
                }
                val index = encoder.dequeueOutputBuffer(encoderInfo, if (decoderDone) 5_000 else 0)
                if (index >= 0) {
                    val output = encoder.getOutputBuffer(index)!!
                    val bytes = ByteArray(encoderInfo.size)
                    output.position(encoderInfo.offset)
                    output.get(bytes)
                    when {
                        encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 -> config = bytes
                        encoderInfo.size > 0 -> {
                            if (encoded.isEmpty()) keyFlags = encoderInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
                            encoded += bytes
                        }
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if (encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }

            // Every rendered frame must come back, starting with a keyframe
            if (config == null || keyFlags == 0 || encoded.size != renderedUs.size) return null
            renderedUs.sort()
            // No B-frames, so output order is display order
            return encoded.mapIndexed { i, data ->
                if (i == 0) Sample(config + data, renderedUs[0], MediaCodec.BUFFER_FLAG_KEY_FRAME)
                else Sample(data, renderedUs[i], 0)
            }
        } finally {
            decoder?.release()
            encoder.release()
            surface?.release()
        }
    }

    private fun canEncodeHead(format: MediaFormat): Boolean {
        val mime = format.getString(MediaFormat.KEY_MIME)
        if (mime != MediaFormat.MIMETYPE_VIDEO_AVC && mime != MediaFormat.MIMETYPE_VIDEO_HEVC) return false
        // A surface round trip would lose HDR and 10 bit detail
        val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG) return false
        return format.getInteger(MediaFormat.KEY_PROFILE, 0) !in TEN_BIT_PROFILES
    }

    private fun codecConfig(format: MediaFormat): ByteArray =
        (0..2).mapNotNull { format.getByteBuffer("csd-$it") }.fold(EMPTY) { acc, csd ->
            acc + ByteArray(csd.remaining()).also { csd.duplicate().get(it) }
        }

    private fun MediaExtractor.findTrack(prefix: String) =
        (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }

    private companion object {
        const val MAX_HEAD_US = 10_000_000L
        val EMPTY = ByteArray(0)
        val TEN_BIT_PROFILES = setOf(
            CodecProfileLevel.AVCProfileHigh10,
            CodecProfileLevel.HEVCProfileMain10,
            CodecProfileLevel.HEVCProfileMain10HDR10,
            CodecProfileLevel.HEVCProfileMain10HDR10Plus,
        )
    }
}
