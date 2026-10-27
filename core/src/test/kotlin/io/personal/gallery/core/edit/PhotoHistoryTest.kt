package io.personal.gallery.core.edit

import org.junit.Assert.*
import org.junit.Test

class PhotoHistoryTest {
    private val stroke = Annotation.Stroke(StrokeKind.FREE, listOf(NPoint(.2f, .3f), NPoint(.6f, .4f)), -1, .01f)
    private val mask = MaskStroke(listOf(NPoint(.5f, .5f)), .04f, false)

    @Test
    fun sequentialUndoRedoIncludesMaskEraseClearLamaAndOtherTools() {
        val history = EditHistory()
        val snapshots = mutableListOf(history.current)
        fun edit(change: (PhotoEditState) -> PhotoEditState) {
            history.push(change(history.current))
            snapshots += history.current
        }
        edit { it.copy(annotations = listOf(stroke)) }
        edit { it.copy(maskStrokes = listOf(mask)) }
        edit { it.copy(maskStrokes = it.maskStrokes + mask.copy(erase = true)) }
        edit { it.copy(maskStrokes = emptyList()) }
        edit { it.copy(maskStrokes = listOf(mask)) }
        val patch = Annotation.Inpaint(NRect(.1f, .1f, .8f, .8f), listOf(mask), "ready-patch")
        edit { it.copy(annotations = it.annotations + patch, maskStrokes = emptyList()) }
        edit { it.copy(annotations = it.annotations + Annotation.Redaction(NRect(.1f, .1f, .3f, .3f), RedactMode.FILL, -16777216)) }
        edit { it.copy(texts = it.texts + TextItem("Текст")) }
        edit { it.copy(canvas = CanvasState(CanvasAspect.R9_16, 0.8f, 0.1f, -0.05f)) }
        edit { it.copy(crop = CropState(NRect(.1f, .2f, .9f, .8f), 1, 3f, AspectPreset.R4_3)) }
        edit { it.copy(outputScale = .5f) }
        for (expected in snapshots.dropLast(1).asReversed()) assertEquals(expected, history.undo())
        assertFalse(history.canUndo)
        for (expected in snapshots.drop(1)) assertEquals(expected, history.redo())
        assertFalse(history.canRedo)
        // Результат остаётся ссылкой на ту же заплатку: повтор не требует нового запуска LaMa.
        assertEquals("ready-patch", history.current.annotations.filterIsInstance<Annotation.Inpaint>().single().patchKey)
    }

    @Test
    fun newMaskAfterUndoDiscardsRedoButNoOpDoesNot() {
        val history = EditHistory()
        history.push(history.current.copy(maskStrokes = listOf(mask)))
        history.push(history.current.copy(maskStrokes = emptyList()))
        history.undo()
        history.push(history.current)
        assertTrue(history.canRedo)
        history.push(history.current.copy(maskStrokes = listOf(mask, mask.copy(erase = true))))
        assertFalse(history.canRedo)
        assertEquals(listOf(mask), history.undo().maskStrokes)
    }

    @Test
    fun maskDraftHasHistoryButIsNotAnExportedPhotoEdit() {
        val history = EditHistory()
        history.push(history.current.copy(maskStrokes = listOf(mask)))
        assertTrue(history.canUndo)
        assertTrue(history.current.isUnchanged)
        assertEquals(emptyList<MaskStroke>(), history.undo().maskStrokes)
    }

    @Test
    fun cropAspectLockAndTextEditsFollowHistory() {
        val h = EditHistory()
        val square = h.current.copy(crop = CropState(aspect = AspectPreset.SQUARE))
        h.push(square)
        val text = TextItem("Первый", fill = TextFill.BLACK)
        h.push(h.current.copy(annotations = listOf(stroke), texts = listOf(text)))
        val beforeErase = h.current
        h.push(h.current.copy(annotations = emptyList(), texts = listOf(text.copy(text = "Правка", rotationDeg = 30f))))
        assertEquals(beforeErase, h.undo())
        assertEquals(square, h.undo())
        assertEquals(AspectPreset.FREE, h.undo().crop.aspect)
        assertEquals(AspectPreset.SQUARE, h.redo().crop.aspect)
        assertEquals(beforeErase, h.redo())
        assertEquals("Правка", h.redo().texts.single().text)
    }
}
