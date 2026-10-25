package io.personal.gallery.core.selection

import io.personal.gallery.core.MediaOrder

/**
 * Протягивание выделения.
 *
 * Документированное поведение (ТЗ G2):
 * - Выделяется непрерывный диапазон в порядке сетки от ячейки, где началось удержание ([anchorId]),
 *   до ячейки под пальцем — как в Google Photos. Диагональное движение выделяет всё между точками.
 * - Состояние вычисляется заново от снимка [baseline] при каждом движении, поэтому дрожание пальца
 *   не вызывает хаотичных переключений: возврат пальца назад снимает то, что добавил этот же жест.
 * - [Mode.SELECT]: жест начат на невыбранной ячейке — диапазон добавляется к выбору.
 * - [Mode.DESELECT]: жест начат на уже выбранной ячейке в режиме выбора — диапазон снимается.
 * - Ключи — id медиа, а не позиции, поэтому выбор переживает обновление списка и смену плотности.
 */
class DragSelection private constructor(
    val baseline: Set<Long>,
    val anchorId: Long,
    val mode: Mode,
) {
    enum class Mode { SELECT, DESELECT }

    /** Выбор при пальце над [currentId]. Если якорь или текущий элемент исчез из списка — диапазон пуст. */
    fun selectionFor(currentId: Long, order: MediaOrder): Set<Long> {
        val from = order.indexOf(anchorId)
        val to = order.indexOf(currentId)
        if (from < 0 || to < 0) return baseline
        val range = order.range(from, to)
        return when (mode) {
            Mode.SELECT -> baseline + range
            Mode.DESELECT -> baseline - range.toSet()
        }
    }

    companion object {
        fun start(current: Set<Long>, anchorId: Long, selectionModeActive: Boolean): DragSelection {
            val mode = if (selectionModeActive && anchorId in current) Mode.DESELECT else Mode.SELECT
            return DragSelection(current, anchorId, mode)
        }
    }
}

object SelectionLogic {
    fun toggle(current: Set<Long>, id: Long): Set<Long> = if (id in current) current - id else current + id

    /** Убирает из выбора исчезнувшие файлы и не добавляет новые. */
    fun retainExisting(current: Set<Long>, exists: (Long) -> Boolean): Set<Long> {
        if (current.all(exists)) return current
        return current.filterTo(LinkedHashSet()) { exists(it) }
    }
}
