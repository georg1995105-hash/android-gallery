package io.personal.gallery.ui.editor.video

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import io.personal.gallery.core.MediaItem
import io.personal.gallery.core.edit.AudioMode
import io.personal.gallery.core.edit.KeyframeMath
import io.personal.gallery.core.edit.Mp4Inspector
import io.personal.gallery.core.edit.VideoEditState
import io.personal.gallery.core.edit.VideoText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/** Сведения о видео для редактора и выбора режима экспорта. */
data class VideoInfo(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val durationUs: Long,
    val videoMime: String?,
    val audioMime: String?,
    val frameRate: Float,
    val bitrate: Int,
    val isHdr: Boolean,
    val keyframesUs: List<Long>,
) {
    /** Размер кадра так, как его видит зритель (с учётом поворота). */
    val displayWidth: Int get() = if (rotation % 180 != 0) height else width
    val displayHeight: Int get() = if (rotation % 180 != 0) width else height
}

class VideoExportError(message: String, val hdrUnsupported: Boolean = false) : Exception(message)

object VideoTools {
    private val mp4CopyVideo = setOf(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265, MimeTypes.VIDEO_MP4V, MimeTypes.VIDEO_AV1)
    private val mp4CopyAudio = setOf(MimeTypes.AUDIO_AAC)

    fun probe(context: Context, uri: Uri): VideoInfo {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var videoIndex = -1
            var videoFormat: MediaFormat? = null
            var audioMime: String? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoIndex < 0) {
                    videoIndex = i
                    videoFormat = f
                } else if (mime.startsWith("audio/") && audioMime == null) {
                    audioMime = mime
                }
            }
            val vf = videoFormat ?: throw VideoExportError("В файле нет видеодорожки")
            val keyframes = ArrayList<Long>()
            extractor.selectTrack(videoIndex)
            while (true) {
                val t = extractor.sampleTime
                if (t < 0) break
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) keyframes += t
                if (!extractor.advance()) break
            }
            val retriever = MediaMetadataRetriever()
            val (rotation, bitrate, durationMs) = try {
                retriever.setDataSource(context, uri)
                Triple(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0,
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                )
            } finally {
                retriever.release()
            }
            val transfer = if (vf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) vf.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
            val durationUs = if (vf.containsKey(MediaFormat.KEY_DURATION)) vf.getLong(MediaFormat.KEY_DURATION) else durationMs * 1000
            return VideoInfo(
                width = vf.getInteger(MediaFormat.KEY_WIDTH),
                height = vf.getInteger(MediaFormat.KEY_HEIGHT),
                rotation = rotation,
                durationUs = durationUs,
                videoMime = vf.getString(MediaFormat.KEY_MIME),
                audioMime = audioMime,
                frameRate = if (vf.containsKey(MediaFormat.KEY_FRAME_RATE)) runCatching { vf.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }
                    .getOrElse { vf.getFloat(MediaFormat.KEY_FRAME_RATE) } else 0f,
                bitrate = bitrate,
                isHdr = transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG,
                keyframesUs = keyframes,
            )
        } finally {
            extractor.release()
        }
    }

    fun canCopyLosslessly(info: VideoInfo): Boolean =
        info.videoMime in mp4CopyVideo && (info.audioMime == null || info.audioMime in mp4CopyAudio)

    /** Кадры для шкалы времени. */
    fun timelineFrames(context: Context, uri: Uri, durationUs: Long, count: Int, heightPx: Int): List<Bitmap> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            (0 until count).mapNotNull { i ->
                val t = durationUs * i / count + durationUs / (count * 2)
                runCatching {
                    retriever.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, heightPx * 16 / 9, heightPx)
                }.getOrNull()
            }
        } finally {
            retriever.release()
        }
    }

    /**
     * Обрезка без перекодирования: копирование сжатых данных от ключевого кадра [startUs] до ключевого кадра [endUs]
     * (не включая). Временные метки пересчитываются от нуля — в файле нет скрытых за списком правок кадров и звука.
     */
    suspend fun trimLossless(
        context: Context,
        uri: Uri,
        info: VideoInfo,
        startUs: Long,
        endUs: Long,
        out: File,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        copyTracks(context, uri, startUs, endUs, out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4, includeVideo = true, rotation = info.rotation, onProgress)
    }

    /** Звук отдельным файлом без перекодирования. Возвращает расширение файла или null, если копирование невозможно. */
    suspend fun extractAudioLossless(
        context: Context,
        uri: Uri,
        info: VideoInfo,
        startUs: Long,
        endUs: Long,
        dir: File,
        onProgress: (Float) -> Unit,
    ): File? = withContext(Dispatchers.IO) {
        val (format, ext) = when (info.audioMime) {
            MimeTypes.AUDIO_AAC -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "m4a"
            MimeTypes.AUDIO_OPUS -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG to "ogg"
            MimeTypes.AUDIO_VORBIS -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to "webm"
            else -> return@withContext null
        }
        val out = File(dir, "audio_${System.currentTimeMillis()}.$ext")
        copyTracks(context, uri, startUs, endUs, out, format, includeVideo = false, rotation = 0, onProgress)
        out
    }

    private suspend fun copyTracks(
        context: Context,
        uri: Uri,
        startUs: Long,
        endUs: Long,
        out: File,
        outputFormat: Int,
        includeVideo: Boolean,
        rotation: Int,
        onProgress: (Float) -> Unit,
    ) {
        val extractors = mutableListOf<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var started = false
        try {
            val probe = MediaExtractor().apply { setDataSource(context, uri, null) }
            extractors += probe
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until probe.trackCount) {
                val mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/") && videoTrack < 0) videoTrack = i
                if (mime.startsWith("audio/") && audioTrack < 0) audioTrack = i
            }
            if (includeVideo && videoTrack < 0) throw VideoExportError("Нет видеодорожки")
            if (!includeVideo && audioTrack < 0) throw VideoExportError("В видео нет звуковой дорожки")

            val m = MediaMuxer(out.absolutePath, outputFormat)
            muxer = m
            if (includeVideo) m.setOrientationHint(rotation)

            class Source(val extractor: MediaExtractor, val muxerTrack: Int, val isVideo: Boolean) {
                var done = false
            }
            val sources = mutableListOf<Source>()
            var maxInput = 1 shl 20
            fun open(track: Int, isVideo: Boolean): Source {
                val ex = MediaExtractor().apply { setDataSource(context, uri, null) }
                extractors += ex
                ex.selectTrack(track)
                val format = ex.getTrackFormat(track)
                if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxInput = max(maxInput, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                return Source(ex, m.addTrack(format), isVideo)
            }
            if (includeVideo) sources += open(videoTrack, true)
            if (audioTrack >= 0) sources += open(audioTrack, false)

            // Начало: для видео — ключевой кадр не позже startUs; звук — с того же момента.
            var actualStart = startUs
            sources.firstOrNull { it.isVideo }?.let { v ->
                v.extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                actualStart = max(0L, v.extractor.sampleTime)
            }
            sources.filter { !it.isVideo }.forEach { it.extractor.seekTo(actualStart, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }

            m.start()
            started = true
            val buffer = ByteBuffer.allocateDirect(max(maxInput, 8 shl 20))
            val info = MediaCodec.BufferInfo()
            var written = 0L
            val span = (endUs - actualStart).coerceAtLeast(1)
            while (true) {
                currentCoroutineContext().ensureActive()
                // Конец дорожки — только -1. Отрицательные метки бывают у AAC с задержкой кодера (список правок MP4):
                // раньше такая дорожка считалась пустой, и звук пропадал целиком.
                val next = sources.filter { !it.done && it.extractor.sampleTime != -1L }.minByOrNull { it.extractor.sampleTime }
                    ?: break
                val ex = next.extractor
                val t = ex.sampleTime
                val sync = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                when {
                    // Конец: для видео — первый ключевой кадр на границе; звук — точно по границе.
                    t >= endUs && (!next.isVideo || sync) -> {
                        next.done = true
                        continue
                    }
                    // Кадры до начала и после конца (в порядке декодирования) не записываются.
                    t < actualStart || t >= endUs -> Unit
                    else -> {
                        val size = ex.readSampleData(buffer, 0)
                        if (size >= 0) {
                            info.set(0, size, t - actualStart, if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                            m.writeSampleData(next.muxerTrack, buffer, info)
                            written++
                            if (next.isVideo || !includeVideo) onProgress(((t - actualStart).toFloat() / span).coerceIn(0f, 1f))
                        }
                    }
                }
                if (!ex.advance()) next.done = true
            }
            if (written == 0L) throw VideoExportError("В выбранном диапазоне нет данных")
        } finally {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            extractors.forEach { runCatching { it.release() } }
        }
    }

    /** Что фактически оказалось в готовом файле: длительность и наличие звука/видео. */
    data class OutputCheck(val durationMs: Long, val hasAudio: Boolean, val hasVideo: Boolean)

    fun checkOutput(file: File): OutputCheck {
        if (!file.isFile || file.length() == 0L) return OutputCheck(0, hasAudio = false, hasVideo = false)
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            OutputCheck(
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
                hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes",
            )
        } catch (e: Exception) {
            OutputCheck(0, hasAudio = false, hasVideo = false)
        } finally {
            retriever.release()
        }
    }

    /** Проверка MP4: в файле не должно быть скрытого списком правок содержимого. */
    fun verifyNoHiddenContent(file: File) {
        val report = file.inputStream().use { Mp4Inspector.inspect(it) }
        val hidden = report.hiddenContentSec()
        if (hidden > 0) {
            throw VideoExportError("Проверка не пройдена: в файле обнаружено %.1f с скрытого содержимого".format(hidden))
        }
    }

    /** Кадр в полном разрешении как фото. */
    fun grabFrame(context: Context, uri: Uri, timeUs: Long): Bitmap {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            return retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: throw VideoExportError("Не удалось получить кадр")
        } finally {
            retriever.release()
        }
    }

    fun hasHevcEncoder(): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        info.isEncoder && info.isHardwareAccelerated && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, true) }
    }

    fun ensureSpace(dir: File, bytes: Long) {
        val free = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (free < bytes + 100L * 1024 * 1024) throw VideoExportError("Недостаточно свободного места на устройстве")
    }

    /**
     * Экспорт с перекодированием через Media3 Transformer: точная обрезка, кадрирование, поворот,
     * звук и надписи. HDR сохраняется, если устройство умеет его кодировать; иначе — ошибка с выбором SDR.
     */
    suspend fun exportWithTransformer(
        context: Context,
        uri: Uri,
        info: VideoInfo,
        state: VideoEditState,
        out: File,
        toneMapToSdr: Boolean,
        onProgress: (Float) -> Unit,
        audioOnly: Boolean = false,
    ): ExportResult = coroutineScope {
        val clipping = ExoMediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(state.startMs)
            .setEndPositionMs(state.endMs)
            .build()
        val mediaItem = ExoMediaItem.Builder().setUri(uri).setClippingConfiguration(clipping).build()

        val videoEffects = mutableListOf<Effect>()
        val turns = Math.floorMod(state.quarterTurns, 4)
        if (turns != 0) {
            // Media3 поворачивает против часовой; пользователь поворачивает по часовой.
            videoEffects += ScaleAndRotateTransformation.Builder().setRotationDegrees(360f - 90f * turns).build()
        }
        var frameW = if (turns % 2 == 1) info.displayHeight else info.displayWidth
        var frameH = if (turns % 2 == 1) info.displayWidth else info.displayHeight
        state.aspect.ratio?.let { ratio ->
            val (x, y, w, h) = KeyframeMath.cropRect(frameW, frameH, ratio).let { Quad(it[0], it[1], it[2], it[3]) }
            val left = -1f + 2f * x / frameW
            val right = -1f + 2f * (x + w) / frameW
            val top = 1f - 2f * y / frameH
            val bottom = 1f - 2f * (y + h) / frameH
            videoEffects += Crop(left, right, bottom, top)
            frameW = w
            frameH = h
        }
        if (state.texts.isNotEmpty()) {
            val overlays = state.texts.map { TimedTextOverlay(it, state.startMs, frameW, frameH) as TextureOverlay }
            videoEffects += OverlayEffect(ImmutableList.copyOf(overlays))
        }

        val originalAudio = mutableListOf<AudioProcessor>()
        if (state.audioMode == AudioMode.MIX && state.originalVolume != 1f) originalAudio += gain(state.originalVolume)
        val removeAudio = state.audioMode == AudioMode.MUTE || state.audioMode == AudioMode.REPLACE
        val main = if (audioOnly) {
            // Извлечение звука с перекодированием в AAC (.m4a), когда копирование потока невозможно.
            EditedMediaItem.Builder(mediaItem).setRemoveVideo(true).build()
        } else {
            EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(removeAudio)
                .setEffects(Effects(originalAudio, videoEffects))
                .build()
        }

        val sequences = mutableListOf(EditedMediaItemSequence(main))
        val added = state.addedAudio
        if (!audioOnly && added != null && (state.audioMode == AudioMode.REPLACE || state.audioMode == AudioMode.MIX)) {
            val audioItem = ExoMediaItem.Builder()
                .setUri(Uri.parse(added))
                .setClippingConfiguration(
                    ExoMediaItem.ClippingConfiguration.Builder().setEndPositionMs(state.endMs - state.startMs).build(),
                )
                .build()
            val processors = if (state.addedVolume != 1f) listOf(gain(state.addedVolume)) else emptyList()
            sequences += EditedMediaItemSequence(
                EditedMediaItem.Builder(audioItem).setRemoveVideo(true).setEffects(Effects(processors, emptyList())).build(),
            )
        }
        val composition = Composition.Builder(sequences)
            .setHdrMode(if (toneMapToSdr) Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL else Composition.HDR_MODE_KEEP_HDR)
            .build()

        val videoMime = if (hasHevcEncoder()) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        val encoderSettings = VideoEncoderSettings.Builder().apply { if (info.bitrate > 0) setBitrate(info.bitrate) }.build()
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(encoderSettings)
            .setEnableFallback(true)
            .build()

        val mainHandler = Handler(Looper.getMainLooper())
        suspendCancellableCoroutine { cont ->
            var transformer: Transformer? = null
            val progressJob = launch(Dispatchers.Main) {
                val holder = ProgressHolder()
                while (true) {
                    delay(300)
                    val t = transformer ?: continue
                    if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
                }
            }
            mainHandler.post {
                val created = Transformer.Builder(context)
                    .setVideoMimeType(videoMime)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            progressJob.cancel()
                            if (cont.isActive) cont.resume(exportResult)
                        }

                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            progressJob.cancel()
                            // Отдельного кода «HDR не поддерживается» нет: для HDR-исходника без тональной компрессии
                            // неподдерживаемый формат кодирования означает, что кодер не умеет HDR.
                            val hdr = info.isHdr && !toneMapToSdr &&
                                exportException.errorCode == ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED
                            val message = if (hdr) {
                                "Устройство не умеет кодировать HDR-видео в этом режиме"
                            } else {
                                "Ошибка перекодирования: ${exportException.errorCodeName}"
                            }
                            if (cont.isActive) cont.resumeWithException(VideoExportError(message, hdrUnsupported = hdr))
                        }
                    })
                    .build()
                transformer = created
                if (cont.isActive) created.start(composition, out.absolutePath)
            }
            cont.invokeOnCancellation {
                progressJob.cancel()
                mainHandler.post { runCatching { transformer?.cancel() } }
            }
        }
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)

    private fun gain(volume: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
        for (channels in 1..2) {
            putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(channels, channels).scaleBy(volume))
        }
    }

    /** Надпись, видимая только в своём интервале (время — от начала обрезанного видео). */
    private class TimedTextOverlay(
        private val text: VideoText,
        trimStartMs: Long,
        frameW: Int,
        frameH: Int,
    ) : BitmapOverlay() {
        private val fromUs = (text.startMs - trimStartMs) * 1000
        private val toUs = (text.endMs - trimStartMs) * 1000
        private val empty = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        private val rendered: Bitmap = renderText(text.text, text.size * frameH, text.color)
        private val settings: OverlaySettings = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(text.centerX * 2f - 1f, 1f - text.centerY * 2f)
            .build()

        override fun getBitmap(presentationTimeUs: Long): Bitmap =
            if (presentationTimeUs in fromUs until toUs) rendered else empty

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
    }

    fun renderText(text: String, sizePx: Float, color: Int): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = sizePx.coerceAtLeast(8f)
            textAlign = Paint.Align.LEFT
            setShadowLayer(sizePx * 0.08f, 0f, sizePx * 0.04f, 0xAA000000.toInt())
        }
        val lines = text.split('\n')
        val pad = (sizePx * 0.3f).roundToInt()
        val w = (lines.maxOf { paint.measureText(it) } + pad * 2).roundToInt().coerceAtLeast(2)
        val lineH = paint.fontSpacing
        val h = (lineH * lines.size + pad * 2).roundToInt().coerceAtLeast(2)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        lines.forEachIndexed { i, line -> canvas.drawText(line, pad.toFloat(), pad - paint.ascent() + i * lineH, paint) }
        return bitmap
    }

    // --- Публикация в MediaStore ---

    private fun folderFor(item: MediaItem, defaultRoot: String): String {
        val path = item.relativePath.orEmpty()
        return if (path.startsWith("DCIM/") || path.startsWith("$defaultRoot/")) path else "$defaultRoot/Галерея/"
    }

    private fun baseName(item: MediaItem) = item.displayName.substringBeforeLast('.', item.displayName).ifBlank { "VID" }

    /** Публикация готового файла через IS_PENDING; при ошибке незавершённая запись удаляется. */
    fun publish(context: Context, file: File, kind: Kind, item: MediaItem, dateTakenMs: Long?): Long {
        val resolver = context.contentResolver
        val stamp = System.currentTimeMillis() % 1_000_000
        val (collection, mime, folder, name) = when (kind) {
            Kind.VIDEO -> Quadruple(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "video/mp4",
                folderFor(item, Environment.DIRECTORY_MOVIES), "${baseName(item)}_edit_$stamp.mp4",
            )
            Kind.FRAME -> Quadruple(
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), "image/jpeg",
                folderFor(item, Environment.DIRECTORY_PICTURES).let { if (it.startsWith("Movies/")) "Pictures/Галерея/" else it },
                "${baseName(item)}_frame_$stamp.jpg",
            )
            Kind.AUDIO -> {
                val ext = file.extension
                val mimeType = when (ext) { "m4a" -> "audio/mp4"; "ogg" -> "audio/ogg"; "webm" -> "audio/webm"; else -> "audio/mp4" }
                Quadruple(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), mimeType,
                    "${Environment.DIRECTORY_MUSIC}/Галерея/", "${baseName(item)}_audio_$stamp.$ext",
                )
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (dateTakenMs != null && kind != Kind.AUDIO) put(MediaStore.MediaColumns.DATE_TAKEN, dateTakenMs)
        }
        val target = resolver.insert(collection, values) ?: throw VideoExportError("Android не создал файл для результата")
        try {
            resolver.openOutputStream(target, "w")?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw VideoExportError("Нет доступа к записи результата")
            resolver.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return ContentUris.parseId(target)
        } catch (e: Exception) {
            runCatching { resolver.delete(target, null, null) }
            throw e
        }
    }

    enum class Kind { VIDEO, AUDIO, FRAME }

    private data class Quadruple(val a: Uri, val b: String, val c: String, val d: String)
}
