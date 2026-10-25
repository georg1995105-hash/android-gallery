package io.personal.gallery.core.edit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class VideoEditTest {
    @Test
    fun losslessRangeSnapsToKeyframes() {
        val keys = listOf(0L, 2_000_000L, 4_000_000L, 6_000_000L)
        assertEquals(2_000_000L to 6_000_000L, KeyframeMath.losslessRange(keys, 3_000_000L, 5_000_000L, 8_000_000L))
        assertEquals(4_000_000L to 4_000_000L.plus(2_000_000L), KeyframeMath.losslessRange(keys, 4_000_000L, 4_500_000L, 8_000_000L))
        // Конец после последнего ключевого кадра — до конца файла.
        assertEquals(6_000_000L to 8_000_000L, KeyframeMath.losslessRange(keys, 6_500_000L, 7_000_000L, 8_000_000L))
    }

    @Test
    fun cropRectIsCenteredAndEven() {
        assertArrayEquals(intArrayOf(656, 0, 606, 1080), KeyframeMath.cropRect(1920, 1080, 9f / 16f))
        assertArrayEquals(intArrayOf(0, 0, 1920, 1080), KeyframeMath.cropRect(1920, 1080, 16f / 9f))
    }

    @Test
    fun stateFlags() {
        val s = VideoEditState(0, 10_000, 10_000)
        assertTrue(s.isUnchanged)
        assertTrue(s.copy(startMs = 1000).isTrimOnly)
        assertFalse(s.copy(audioMode = AudioMode.MUTE).isTrimOnly)
        assertFalse(s.copy(quarterTurns = 1).isTrimOnly)
    }

    // --- Синтетический MP4 ---

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeInt(8 + body.size)
            writeBytes(type)
            write(body)
        }
        return out.toByteArray()
    }

    private fun bytes(block: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).block() }.toByteArray()

    private fun mvhd(timescale: Int) = box("mvhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(timescale); writeInt(0); write(ByteArray(80)) })
    private fun mdhd(timescale: Int, duration: Int) = box("mdhd", bytes { writeInt(0); writeInt(0); writeInt(0); writeInt(timescale); writeInt(duration); writeInt(0) })
    private fun hdlr(type: String) = box("hdlr", bytes { writeInt(0); writeInt(0); writeBytes(type); write(ByteArray(12)); writeByte(0) })
    private fun elst(segmentDuration: Int, mediaTime: Int) = box("elst", bytes { writeInt(0); writeInt(1); writeInt(segmentDuration); writeInt(mediaTime); writeInt(0x00010000) })
    private fun stsz(count: Int) = box("stsz", bytes { writeInt(0); writeInt(100); writeInt(count) })

    private fun track(handler: String, timescale: Int, duration: Int, edit: Pair<Int, Int>?) = box(
        "trak",
        (if (edit != null) box("edts", elst(edit.first, edit.second)) else ByteArray(0)) +
            box("mdia", mdhd(timescale, duration) + hdlr(handler) + box("minf", box("stbl", stsz(30)))),
    )

    private fun file(vararg tracks: ByteArray): ByteArray =
        box("ftyp", "isom".toByteArray() + ByteArray(4)) + box("moov", mvhd(1000) + tracks.reduce { a, b -> a + b }) + box("mdat", ByteArray(64))

    @Test
    fun cleanFileHasNoHiddenContent() {
        val mp4 = file(
            track("vide", 90_000, 900_000, 10_000 to 0),
            track("soun", 48_000, 480_000, null),
        )
        val report = Mp4Inspector.inspect(ByteArrayInputStream(mp4))
        assertEquals(2, report.tracks.size)
        assertEquals("vide", report.tracks[0].handler)
        assertEquals(10.0, report.tracks[0].mediaDurationSec, 0.001)
        assertEquals(30L, report.tracks[0].sampleCount)
        assertEquals(0.0, report.hiddenContentSec(), 0.0)
    }

    @Test
    fun editListHidingStartIsDetected() {
        // Дорожка 10 с, но список правок начинает показ с 4-й секунды — 4 с скрыты.
        val mp4 = file(track("vide", 90_000, 900_000, 6_000 to 360_000))
        val report = Mp4Inspector.inspect(ByteArrayInputStream(mp4))
        assertEquals(4.0, report.hiddenContentSec(), 0.01)
    }

    @Test
    fun editListHidingTailIsDetected() {
        // Показ только 3 с из 10.
        val mp4 = file(track("soun", 48_000, 480_000, 3_000 to 0))
        assertEquals(7.0, Mp4Inspector.inspect(ByteArrayInputStream(mp4)).hiddenContentSec(), 0.01)
    }
}
