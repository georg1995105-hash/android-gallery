package io.personal.gallery.selection

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import io.personal.gallery.core.GridModel
import io.personal.gallery.core.MediaEntry
import io.personal.gallery.core.MediaItem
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

}

/** The same numeric id can point to another mounted volume after returning to a saved tab.
 * Keep one volume/version key per group and two longs per selected row, never file paths. */
internal class CatalogSelection(private var restored: Bundle? = null) {
    private var model: GridModel? = null
    private var current = SelectionState()

    private fun GridModel.row(id: Long) =
        (entries.getOrNull(entryIndexOf(id)) as? MediaEntry)?.item?.takeUnless { it.ambiguousId }

    private fun MediaItem.scope() = "$volume:$isVideo:$volumeVersion"

    fun selectionFor(next: GridModel): SelectionState {
        val previous = model
        if (previous === next) return current
        val valid = LinkedHashSet<Long>()
        if (previous != null) {
            for (id in current.selected) {
                val item = previous.row(id) ?: continue
                if (item == next.row(id)) valid.add(id)
            }
        } else restored?.let { saved ->
            for (key in saved.keySet()) {
                val ids = saved.getLongArray(key) ?: continue
                for (i in 0 until ids.lastIndex step 2) {
                    val item = next.row(ids[i]) ?: continue
                    if (item.scope() == key && item.generationModified == ids[i + 1]) valid.add(item.id)
                }
            }
        }
        if (valid == current.selected && !current.dragging) return current
        return SelectionState(valid, initialActive = valid.isNotEmpty())
    }

    fun bind(next: GridModel, selection: SelectionState) {
        model = next
        current = selection
        restored = null
    }

    fun snapshot(): Bundle {
        val bound = model ?: return restored ?: Bundle()
        val groups = current.selected.mapNotNull { bound.row(it) }.groupBy { it.scope() }
        return Bundle().apply {
            for ((key, rows) in groups) {
                val pairs = LongArray(rows.size * 2)
                rows.forEachIndexed { index, item ->
                    pairs[index * 2] = item.id
                    pairs[index * 2 + 1] = item.generationModified
                }
                putLongArray(key, pairs)
            }
        }
    }

    companion object {
        // Legacy long arrays have no volume identity. Do not silently attach those ids to new rows.
        val Saver: Saver<CatalogSelection, Any> = Saver(
            save = { it.snapshot() }, restore = { CatalogSelection(it as? Bundle) },
        )
    }
}

@Composable
fun rememberSelectionState(model: GridModel, loaded: Boolean): SelectionState {
    val slot = rememberSaveable(saver = CatalogSelection.Saver) { CatalogSelection() }
    val selection = remember(slot, model, loaded) { slot.selectionFor(model) }
    SideEffect { if (loaded) slot.bind(model, selection) }
    return selection
}
