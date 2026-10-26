package io.personal.gallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.sin

/**
 * Извлечение звука из настоящего MP4 (H.264 + AAC), записанного кодерами устройства.
 * Звуковая дорожка начинается с отрицательной метки (задержка кодера AAC, как в файлах с телефонов),
 * если MediaMuxer устройства умеет её записать.
 */
@RunWith(AndroidJUnit4::class)
class VideoAudioExtractUiTest {
    @get:Rule(order = 0)
    val permissions: GrantPermissionRule = if (Build.VERSION.SDK_INT >= 33) {
        GrantPermissionRule.grant(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else GrantPermissionRule.grant(Manifest.permission.READ_EXTERNAL_STORAGE)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun extractedAudioIsVerifiedPlayableM4aOfFullLength() {
        compose.onNodeWithTag("tab_photos").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("media_$videoId").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("media_$videoId").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("viewer").fetchSemanticsNodes().isNotEmpty() }
        // Панель просмотра видео скрывается через 3 с; одиночное касание по кадру показывает её снова.
        // Не в центр (там кнопка воспроизведения) и с паузой больше окна двойного касания.
        for (attempt in 1..5) {
            if (compose.onAllNodesWithTag("viewer_edit").fetchSemanticsNodes().isNotEmpty()) break
            compose.onNodeWithTag("viewer_pager").performTouchInput { click(Offset(width * .5f, height * .25f)) }
            // Одиночное касание срабатывает после окна двойного (реальное время): ждём, а не касаемся снова.
            runCatching {
                compose.waitUntil(1_500) { compose.onAllNodesWithTag("viewer_edit").fetchSemanticsNodes().isNotEmpty() }
            }
        }
        compose.onNodeWithTag("viewer_edit").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("tool_Звук").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tool_Звук").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Извлечь звук в отдельный файл").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Извлечь звук в отдельный файл").performClick()

        compose.waitUntil(90_000) { audioCopies().isNotEmpty() }
        compose.waitUntil(30_000) {
            compose.onAllNodesWithText("Звук сохранён", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        val copy = audioCopies().single()
        val retriever = MediaMetadataRetriever()
        val (duration, hasAudio, mime) = try {
            retriever.setDataSource(context, copy)
            Triple(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE),
            )
        } finally {
            retriever.release()
        }
        Log.i(TAG, "audio copy: duration=$duration hasAudio=$hasAudio mime=$mime; source first audio us=$firstAudioUs")
        assertEquals("yes", hasAudio)
        assertTrue("Звук короче исходного: $duration мс", duration >= DURATION_US / 1000 * 8 / 10)
        val name = context.contentResolver.query(copy, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!
            .use { it.moveToFirst(); it.getString(0) }
        assertTrue("Не .m4a: $name", name.endsWith(".m4a"))
        assertArrayEquals("Оригинал изменён", original, context.contentResolver.openInputStream(videoUri)!!.use { it.readBytes() })
    }

    @After
    fun removeAudio() {
        audioCopies().forEach { context.contentResolver.delete(it, null, null) }
    }

    private fun audioCopies(): List<Uri> {
        val list = mutableListOf<Uri>()
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        context.contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("${BASE}_audio_%"), null)!!.use { c ->
            while (c.moveToNext()) list += ContentUris.withAppendedId(collection, c.getLong(0))
        }
        return list
    }

    companion object {
        private const val TAG = "VideoAudioExtractUiTest"
        private const val BASE = "videoaudio_fixture"
        private const val FOLDER = "Movies/VideoAudioExtractUiTest/"
        private const val DURATION_US = 3_000_000L
        private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
        private lateinit var videoUri: Uri
        private var videoId = 0L
        private lateinit var original: ByteArray
        private var firstAudioUs = 0L

        private class Sample(val data: ByteArray, val timeUs: Long, val flags: Int)

        /** Выход кодера до конца потока; данные конфигурации остаются в формате дорожки. */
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
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 320, 240).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 600_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val samples = mutableListOf<Sample>()
            var outFormat: MediaFormat? = null
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = codec.createInputSurface()
                codec.start()
                // Метки кадров с поверхности — время отправки: 90 кадров по ~33 мс дают 3 с видео.
                for (frame in 0 until 90) {
                    val canvas = surface.lockHardwareCanvas()
                    canvas.drawColor(Color.HSVToColor(floatArrayOf(frame * 4f, .7f, .9f)))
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

        /** MP4 с видео и звуком; [audioShiftUs] < 0 — звук начинается раньше нуля (задержка кодера AAC). */
        private fun mux(file: File, video: Pair<MediaFormat, List<Sample>>, audio: Pair<MediaFormat, List<Sample>>, audioShiftUs: Long) {
            val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                val v = muxer.addTrack(video.first)
                val a = muxer.addTrack(audio.first)
                muxer.start()
                val v0 = video.second.first().timeUs
                val info = MediaCodec.BufferInfo()
                for (s in video.second) {
                    info.set(0, s.data.size, s.timeUs - v0, if (s.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(v, ByteBuffer.wrap(s.data), info)
                }
                for (s in audio.second) {
                    info.set(0, s.data.size, s.timeUs + audioShiftUs, 0)
                    muxer.writeSampleData(a, ByteBuffer.wrap(s.data), info)
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        }

        private fun firstAudioTime(file: File): Long {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                val track = (0 until extractor.trackCount).first {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
                }
                extractor.selectTrack(track)
                extractor.sampleTime
            } finally {
                extractor.release()
            }
        }

        @JvmStatic @BeforeClass
        fun createFixture() {
            cleanup()
            val video = encodeVideo()
            val audio = encodeAudio()
            val file = File(context.cacheDir, "$BASE.mp4")
            // Сначала как в файлах с телефонов — звук с отрицательной меткой; если муксер так не умеет — с нуля.
            val shifted = runCatching { mux(file, video, audio, -23_220L) }.isSuccess
            if (!shifted) mux(file, video, audio, 0L)
            firstAudioUs = firstAudioTime(file)
            Log.i(TAG, "fixture: shifted=$shifted, video samples=${video.second.size}, audio samples=${audio.second.size}, " +
                "first audio us=$firstAudioUs, size=${file.length()}")

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$BASE.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
                put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            videoUri = requireNotNull(context.contentResolver.insert(
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
            context.contentResolver.openOutputStream(videoUri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            context.contentResolver.update(videoUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            videoId = ContentUris.parseId(videoUri)
            original = context.contentResolver.openInputStream(videoUri)!!.use { it.readBytes() }
            file.delete()
        }

        @JvmStatic @AfterClass
        fun cleanup() {
            context.contentResolver.delete(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(FOLDER))
        }
    }
}
