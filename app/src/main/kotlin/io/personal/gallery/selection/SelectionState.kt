package io.personal.gallery.selection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import io.personal.gallery.core.MediaOrder
import io.personal.gallery.core.selection.DragSelection
import io.personal.gallery.core.selection.SelectionLogic

/**
 * Состояние множественного выбора одной сетки. Ключи — id медиа (не позиции),
 * поэтому выбор переживает обновления MediaStore, смену плотности сетки и поворот экрана.
 */
@Stable
class SelectionState(initialSelected: Set<Long> = emptySet(), initialActive: Boolean = false) {
    var selected: Set<Long> by mutableStateOf(initialSelected, referentialEqualityPolicy())
        private set
    var active: Boolean by mutableStateOf(initialActive)
        private set
    var dragging: Boolean by mutableStateOf(false)
        private set

    private var drag: DragSelection? = null

    val count: Int get() = selected.size

    fun toggle(id: Long) {
        selected = SelectionLogic.toggle(selected, id)
        if (selected.isEmpty() && drag == null) active = false
    }

    /** Длинное нажатие: вход в режим выбора и начало протягивания от ячейки [id]. */
    fun startDrag(id: Long, order: MediaOrder) {
        val wasActive = active
        active = true
        val d = DragSelection.start(selected, id, wasActive)
        drag = d
        dragging = true
        selected = d.selectionFor(id, order)
    }

    fun dragTo(id: Long, order: MediaOrder) {
        val d = drag ?: return
        val next = d.selectionFor(id, order)
        if (next.size != selected.size || next != selected) selected = next
    }

    fun endDrag() {
        drag = null
        dragging = false
        if (selected.isEmpty()) active = false
    }

    /** Выбор одной ячейки без жеста (доступность, TalkBack). */
    fun selectSingle(id: Long) {
        active = true
        if (id !in selected) selected = selected + id
    }

    fun selectAll(ids: Collection<Long>) {
        active = true
        selected = selected + ids
    }

    fun clear() {
        drag = null
        dragging = false
        selected = emptySet()
        active = false
    }

    fun retain(exists: (Long) -> Boolean) {
        val next = SelectionLogic.retainExisting(selected, exists)
        if (next !== selected) {
            selected = next
            if (next.isEmpty() && drag == null) active = false
        }
    }

    companion object {
        val Saver: Saver<SelectionState, LongArray> = Saver(
            save = { s ->
                val ids = s.selected.toLongArray()
                LongArray(ids.size + 1).also { a ->
                    a[0] = if (s.active) 1L else 0L
                    ids.copyInto(a, 1)
                }
            },
            restore = { a -> SelectionState(a.drop(1).toSet(), a.firstOrNull() == 1L) },
        )
    }
}

@Composable
fun rememberSelectionState(): SelectionState =
    rememberSaveable(saver = SelectionState.Saver) { SelectionState() }
