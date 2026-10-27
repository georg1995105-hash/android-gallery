package io.personal.gallery

import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.sin

/**
 * Синтетическое видео H.264 + AAC, записанное кодерами устройства: мелкая шахматка (видно, где мозаика,
 * а где нет) и красный квадрат, который движется слева направо (объект для мозаики с контрольными точками).
 */
object TestVideo {
    const val WIDTH = 320
    const val HEIGHT = 240
    const val FRAMES = 90
    const val DURATION_US = 3_000_000L
    const val CHECKER = 8

    /** Левый край красного квадрата на кадре [frame] (пиксели). */
    fun squareLeft(frame: Int): Float = 20f + frame * 2.4f
    const val SQUARE = 48f
    const val SQUARE_TOP = 96f

    private class Sample(val data: ByteArray, val timeUs: Long, val flags: Int)

    fun write(file: File) {
        val video = encodeVideo()
        val audio = encodeAudio()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            val v = muxer.addTrack(video.first)
            val a = muxer.addTrack(audio.first)
            muxer.start()
            // Метки поверхности кодера — время отправки и неравномерны; кадр i получает ровно i × 33,333 мс,
            // чтобы положение квадрата однозначно определялось временем.
            val order = video.second.map { it.timeUs }.sorted()
            val info = MediaCodec.BufferInfo()
            for (s in video.second) {
                info.set(0, s.data.size, order.indexOf(s.timeUs) * 1_000_000L / 30, if (s.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                muxer.writeSampleData(v, ByteBuffer.wrap(s.data), info)
            }
            for (s in audio.second) {
                info.set(0, s.data.size, s.timeUs, 0)
                muxer.writeSampleData(a, ByteBuffer.wrap(s.data), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    private fun drain(codec: MediaCodec, out: MutableList<Sample>, untilEnd: Boolean): MediaFormat? {
        var format: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEnd) return format
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)!!
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val bytes = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.get(bytes)
                        out += Sample(bytes, info.presentationTimeUs, info.flags)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return format
                }
            }
        }
    }

    private fun encodeVideo(): Pair<MediaFormat, List<Sample>> {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val samples = mutableListOf<Sample>()
        var outFormat: MediaFormat? = null
        val light = Paint().apply { color = Color.rgb(230, 230, 230) }
        val red = Paint().apply { color = Color.rgb(220, 30, 30) }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()
            // Метки кадров с поверхности — время отправки: 90 кадров по ~33 мс дают 3 с видео.
            for (frame in 0 until FRAMES) {
                val canvas = surface.lockHardwareCanvas()
                canvas.drawColor(Color.rgb(30, 30, 30))
                for (y in 0 until HEIGHT / CHECKER) for (x in 0 until WIDTH / CHECKER) {
                    if ((x + y) % 2 == 0) canvas.drawRect(x * CHECKER.toFloat(), y * CHECKER.toFloat(),
                        (x + 1) * CHECKER.toFloat(), (y + 1) * CHECKER.toFloat(), light)
                }
                val left = squareLeft(frame)
                canvas.drawRect(left, SQUARE_TOP, left + SQUARE, SQUARE_TOP + SQUARE, red)
                surface.unlockCanvasAndPost(canvas)
                drain(codec, samples, untilEnd = false)?.let { outFormat = it }
                Thread.sleep(33)
            }
            codec.signalEndOfInputStream()
            drain(codec, samples, untilEnd = true)?.let { outFormat = it }
            surface.release()
        } finally {
            codec.stop()
            codec.release()
        }
        return requireNotNull(outFormat) { "Кодер видео не сообщил формат" } to samples
    }

    private fun encodeAudio(): Pair<MediaFormat, List<Sample>> {
        val rate = 44_100
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val samples = mutableListOf<Sample>()
        var outFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val total = (rate * DURATION_US / 1_000_000).toInt()
            var written = 0
            while (written < total) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val buffer: ByteBuffer = codec.getInputBuffer(index)!!
                    buffer.clear()
                    val count = minOf(1024, total - written, buffer.capacity() / 2)
                    for (i in 0 until count) {
                        val v = (sin(2 * PI * 440 * (written + i) / rate) * 12_000).toInt()
                        buffer.put((v and 0xFF).toByte())
                        buffer.put((v shr 8 and 0xFF).toByte())
                    }
                    codec.queueInputBuffer(index, 0, count * 2, written * 1_000_000L / rate, 0)
                    written += count
                }
                drain(codec, samples, untilEnd = false)?.let { outFormat = it }
            }
            while (true) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    codec.queueInputBuffer(index, 0, 0, DURATION_US, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(codec, samples, untilEnd = false)?.let { outFormat = it }
            }
            drain(codec, samples, untilEnd = true)?.let { outFormat = it }
        } finally {
            codec.stop()
            codec.release()
        }
        return requireNotNull(outFormat) { "Кодер звука не сообщил формат" } to samples
    }
}
