package io.personal.gallery.core.edit

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

enum class AudioMode { KEEP, MUTE, REPLACE, MIX }
enum class VideoAspect(val label: String, val ratio: Float?) {
    ORIGINAL("Исходный", null),
    R16_9("16:9", 16f / 9f),
    R9_16("9:16", 9f / 16f),
    SQUARE("1:1", 1f),
    R4_3("4:3", 4f / 3f),
}

/** Надпись на видео с периодом показа. Координаты центра — доля кадра. */
data class VideoText(
    val text: String,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.85f,
    val size: Float = 0.06f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val startMs: Long,
    val endMs: Long,
)

/** Правка видео. Обрезка по времени (trim) и кадрирование (crop) — разные операции. */
data class VideoEditState(
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val aspect: VideoAspect = VideoAspect.ORIGINAL,
    val quarterTurns: Int = 0,
    val audioMode: AudioMode = AudioMode.KEEP,
    val originalVolume: Float = 1f,
    val addedVolume: Float = 1f,
    val addedAudio: String? = null,
    val texts: List<VideoText> = emptyList(),
) {
    val isTrimmed: Boolean get() = startMs > 0 || endMs < durationMs
    /** Только обрезка по времени — единственная операция, допускающая копирование потоков без перекодирования. */
    val isTrimOnly: Boolean
        get() = aspect == VideoAspect.ORIGINAL && Math.floorMod(quarterTurns, 4) == 0 && audioMode == AudioMode.KEEP &&
            texts.isEmpty()
    val isUnchanged: Boolean get() = !isTrimmed && isTrimOnly
}

object KeyframeMath {
    /**
     * Диапазон, который получится при копировании без перекодирования:
     * начало — ближайший ключевой кадр не позже [startUs], конец — ближайший ключевой кадр не раньше [endUs]
     * (или конец файла). Так каждая группа кадров самодостаточна и в файле нет «скрытых» кадров.
     */
    fun losslessRange(keyframesUs: List<Long>, startUs: Long, endUs: Long, durationUs: Long): Pair<Long, Long> {
        if (keyframesUs.isEmpty()) return 0L to durationUs
        val sorted = keyframesUs.sorted()
        val start = sorted.lastOrNull { it <= startUs } ?: sorted.first()
        val end = sorted.firstOrNull { it >= endUs && it > start } ?: durationUs
        return start to end
    }

    /** Центрированный кадр нужных пропорций внутри w×h: (left, top, width, height) в пикселях, чётные размеры. */
    fun cropRect(width: Int, height: Int, ratio: Float): IntArray {
        val frameRatio = width.toFloat() / height
        var w = width
        var h = height
        if (ratio > frameRatio) h = (width / ratio).toInt() else w = (height * ratio).toInt()
        w -= w % 2
        h -= h % 2
        val left = (width - w) / 2
        val top = (height - h) / 2
        // Чётные смещения — без сдвига цветовой субдискретизации 4:2:0.
        return intArrayOf(left - left % 2, top - top % 2, w, h)
    }
}

/**
 * Минимальный разбор MP4 для проверки результата: длительность дорожек и списки правок (edit lists).
 * Цель — убедиться, что «обрезанный» файл не содержит скрытых списком правок кадров и звука.
 */
object Mp4Inspector {
    data class Track(
        val handler: String,
        val timescale: Long,
        val mediaDuration: Long,
        val sampleCount: Long,
        val editMediaTimes: List<Long>,
        val editDurations: List<Long>,
    ) {
        val mediaDurationSec: Double get() = if (timescale > 0) mediaDuration.toDouble() / timescale else 0.0
        /** Сколько секунд медиа скрыто списком правок в начале дорожки. */
        fun hiddenLeadSec(): Double {
            val first = editMediaTimes.firstOrNull { it >= 0 } ?: return 0.0
            return if (timescale > 0) first.toDouble() / timescale else 0.0
        }
    }

    data class Report(val movieTimescale: Long, val tracks: List<Track>) {
        /** Скрытые данные: смещение начала больше [toleranceSec] или правка показывает меньше, чем есть в дорожке. */
        fun hiddenContentSec(toleranceSec: Double = 0.1): Double {
            var worst = 0.0
            for (t in tracks) {
                worst = maxOf(worst, t.hiddenLeadSec())
                if (t.editDurations.isNotEmpty() && movieTimescale > 0) {
                    val shown = t.editDurations.sum().toDouble() / movieTimescale
                    worst = maxOf(worst, t.mediaDurationSec - t.hiddenLeadSec() - shown)
                }
            }
            return if (worst > toleranceSec) worst else 0.0
        }
    }

    private val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "edts")

    fun inspect(input: InputStream): Report {
        val data = DataInputStream(input.buffered())
        var movieTimescale = 0L
        val tracks = mutableListOf<Track>()
        // Текущая дорожка
        var handler = ""
        var timescale = 0L
        var duration = 0L
        var samples = 0L
        var mediaTimes = mutableListOf<Long>()
        var segDurations = mutableListOf<Long>()
        var inTrack = false
        var trackEnd = Long.MAX_VALUE
        var pos = 0L

        fun finishTrack() {
            if (inTrack) tracks += Track(handler, timescale, duration, samples, mediaTimes, segDurations)
            inTrack = false
        }

        while (true) {
            if (inTrack && pos >= trackEnd) finishTrack()
            val size32 = try { data.readInt().toLong() and 0xFFFFFFFFL } catch (_: EOFException) { break }
            val type = ByteArray(4).also { data.readFully(it) }.toString(Charsets.ISO_8859_1)
            var header = 8L
            val size = when (size32) {
                1L -> { header = 16; data.readLong() }
                0L -> Long.MAX_VALUE
                else -> size32
            }
            pos += header
            val body = size - header
            when {
                type in containers -> {
                    if (type == "trak") {
                        finishTrack()
                        inTrack = true
                        trackEnd = pos + body
                        handler = ""; timescale = 0; duration = 0; samples = 0
                        mediaTimes = mutableListOf(); segDurations = mutableListOf()
                    }
                    continue // заходим внутрь контейнера
                }
                type == "mvhd" || type == "mdhd" -> {
                    val version = data.readUnsignedByte(); data.skipFully(3)
                    val (ts, dur) = if (version == 1) {
                        data.skipFully(16); data.readInt().toLong() and 0xFFFFFFFFL to data.readLong()
                    } else {
                        data.skipFully(8); (data.readInt().toLong() and 0xFFFFFFFFL) to (data.readInt().toLong() and 0xFFFFFFFFL)
                    }
                    val read = 4 + if (version == 1) 28 else 16
                    data.skipFully(body - read)
                    if (type == "mvhd") movieTimescale = ts else { timescale = ts; duration = dur }
                }
                type == "hdlr" -> {
                    data.skipFully(8)
                    handler = ByteArray(4).also { data.readFully(it) }.toString(Charsets.ISO_8859_1)
                    data.skipFully(body - 12)
                }
                type == "elst" -> {
                    val version = data.readUnsignedByte(); data.skipFully(3)
                    val count = data.readInt()
                    var read = 8L
                    repeat(count) {
                        if (version == 1) {
                            segDurations += data.readLong(); mediaTimes += data.readLong(); read += 16
                        } else {
                            segDurations += data.readInt().toLong() and 0xFFFFFFFFL
                            mediaTimes += data.readInt().toLong(); read += 8
                        }
                        data.skipFully(4); read += 4
                    }
                    data.skipFully(body - read)
                }
                type == "stsz" -> {
                    data.skipFully(8)
                    samples = data.readInt().toLong() and 0xFFFFFFFFL
                    data.skipFully(body - 12)
                }
                else -> {
                    if (size == Long.MAX_VALUE) break
                    data.skipFully(body)
                }
            }
            pos += body
        }
        finishTrack()
        return Report(movieTimescale, tracks)
    }

    private fun DataInputStream.skipFully(n: Long) {
        var left = n
        while (left > 0) {
            val skipped = skip(left)
            if (skipped <= 0) {
                if (read() < 0) throw EOFException()
                left--
            } else {
                left -= skipped
            }
        }
    }
}
