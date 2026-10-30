package io.personal.gallery.core.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

class CleanupGroupsTest {
    private val w = 96
    private val h = 72

    /** Сюжет: плавные пятна; [dx] — сдвиг кадра, [gain]/[bias] — другая экспозиция, [seed] — другой сюжет. */
    private fun scene(seed: Int, dx: Int = 0, gain: Double = 1.0, bias: Int = 0, noise: Int = 0): IntArray {
        val r = Random(seed)
        val blobs = List(6) { Triple(r.nextDouble() * w, r.nextDouble() * h, 40 + r.nextDouble() * 160) }
        val nr = Random(seed * 31 + dx)
        return IntArray(w * h) { i ->
            val x = i % w + dx
            val y = i / w
            var v = 0.0
            for ((bx, by, a) in blobs) v += a * kotlin.math.exp(-((x - bx) * (x - bx) + (y - by) * (y - by)) / 300.0)
            v += 20 * sin(x / 9.0 + seed)
            ((v * gain).toInt() + bias + if (noise > 0) nr.nextInt(-noise, noise + 1) else 0).coerceIn(0, 255)
        }
    }

    private fun doc(lines: List<Int>): IntArray = IntArray(w * h) { i ->
        val y = i / w; val x = i % w
        if (lines.any { y in it until it + 3 } && x in 8 until 88 && (x / 4) % 3 != 0) 30 else 245
    }

    private fun fp(g: IntArray) = Similarity.fingerprint(g, w, h)

    @Test
    fun sameSceneWithShiftExposureAndNoiseIsSimilarDifferentSceneIsNot() {
        val a = fp(scene(1))
        assertTrue(Similarity.similar(a, fp(scene(1, dx = 2, gain = 1.1, bias = 8, noise = 6))))
        assertFalse(Similarity.similar(a, fp(scene(2))))
    }

    @Test
    fun differentDocumentsAreNotSimilarIdenticalOnesAre() {
        val a = fp(doc(listOf(10, 20, 30, 40)))
        assertFalse("Different pages must not group", Similarity.similar(a, fp(doc(listOf(12, 36, 50, 60)))))
        assertTrue(Similarity.similar(a, fp(doc(listOf(10, 20, 30, 40)))))
    }

    @Test
    fun groupsDuplicatesSeriesAndSimilarSeparately() {
        val base = 1_000_000L
        val cands = listOf(
            Candidate(1, false, 500, base, photo = fp(scene(1)), contentHash = "aa"),
            Candidate(2, false, 500, base + 86_400_000, photo = fp(scene(1)), contentHash = "aa"),
            // Series of three within seconds, slightly changing.
            Candidate(3, false, 700, base + 10_000_000, photo = fp(scene(5))),
            Candidate(4, false, 710, base + 10_002_000, photo = fp(scene(5, dx = 3, noise = 4))),
            Candidate(5, false, 690, base + 10_004_000, photo = fp(scene(5, dx = 5, bias = 6))),
            // Same scene taken on another day: similar, not a series.
            Candidate(6, false, 800, base + 20_000_000, photo = fp(scene(7))),
            Candidate(7, false, 820, base + 90_000_000, photo = fp(scene(7, dx = 1, gain = 0.95))),
            // Unrelated.
            Candidate(8, false, 900, base + 30_000_000, photo = fp(scene(9))),
        )
        val dups = CleanupGroups.duplicates(cands)
        assertEquals(1, dups.size)
        assertEquals(listOf(1L, 2L), dups[0].ids)
        assertEquals(1L, dups[0].keep)
        val similar = CleanupGroups.similarPhotos(cands, exclude = setOf(2L))
        val series = similar.single { it.kind == GroupKind.SERIES }
        assertEquals(setOf(3L, 4L, 5L), series.ids.toSet())
        val other = similar.single { it.kind == GroupKind.SIMILAR }
        assertEquals(setOf(6L, 7L), other.ids.toSet())
        assertTrue(similar.none { 8L in it.ids || 1L in it.ids })
        assertEquals(1400L, CleanupGroups.reclaimable(series.copy(keep = 3)) { id -> cands.first { it.id == id }.sizeBytes })
    }

    @Test
    fun similarVideosNeedCloseDurationAndAllFrames() {
        val frames = listOf(fp(scene(1)), fp(scene(2)), fp(scene(3)))
        val frames2 = listOf(fp(scene(1, noise = 5)), fp(scene(2, bias = 5)), fp(scene(3, dx = 1)))
        val other = listOf(fp(scene(1)), fp(scene(4)), fp(scene(3)))
        val cands = listOf(
            Candidate(1, true, 10_000, 0, durationMs = 30_000, video = frames),
            Candidate(2, true, 6_000, 0, durationMs = 30_300, video = frames2),
            Candidate(3, true, 9_000, 0, durationMs = 30_100, video = other),
            Candidate(4, true, 9_000, 0, durationMs = 60_000, video = frames),
        )
        val g = CleanupGroups.similarVideos(cands)
        assertEquals(1, g.size)
        assertEquals(setOf(1L, 2L), g[0].ids.toSet())
        assertEquals(1L, g[0].keep)
    }

    @Test
    fun bestShotPrefersSharpExposedFaces() {
        val sharp = ShotQuality(sharpness = 400.0, meanLuma = .45, clipped = .005)
        val blurred = ShotQuality(sharpness = 60.0, meanLuma = .45, clipped = .005)
        val burnt = ShotQuality(sharpness = 420.0, meanLuma = .85, clipped = .3)
        val s = ShotScore.scores(listOf(blurred, sharp, burnt))
        assertEquals(1, s.indices.maxBy { s[it] })
        val face = ShotQuality(300.0, .45, .01, faces = 1, faceConfidence = .6, faceSharpness = 200.0)
        val noFace = ShotQuality(350.0, .45, .01)
        val f = ShotScore.scores(listOf(noFace, face))
        assertEquals(1, f.indices.maxBy { f[it] })
        assertTrue(ShotScore.reasons(sharp, listOf(blurred)).contains("резче"))
    }

    @Test
    fun sharpnessMeasuresBlur() {
        val img = scene(3, noise = 0)
        val edges = IntArray(w * h) { i -> if ((i % w / 6 + i / w / 6) % 2 == 0) 230 else 20 }
        val soft = IntArray(w * h) { i -> val x = i % w; (125 + 100 * sin(x / 15.0)).toInt() }
        assertTrue(ShotScore.sharpness(edges, w, h) > ShotScore.sharpness(soft, w, h) * 10)
        assertTrue(ShotScore.sharpness(img, w, h) >= 0)
    }
}
