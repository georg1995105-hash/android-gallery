package io.personal.gallery.core

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** Русское форматирование без зависимости от ICU конкретного устройства. */
object RuFormats {
    private val monthsNominative = arrayOf(
        "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
        "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь",
    )
    private val monthsShortGenitive = arrayOf(
        "янв.", "февр.", "мар.", "апр.", "мая", "июн.",
        "июл.", "авг.", "сент.", "окт.", "нояб.", "дек.",
    )
    private val monthsGenitive = arrayOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря",
    )

    /** «Октябрь» для текущего года, «Октябрь 2025» для прошлых. */
    fun monthHeader(year: Int, month: Int, currentYear: Int): String {
        val name = monthsNominative[month - 1]
        return if (year == currentYear) name else "$name $year"
    }

    /** «25 окт. 2026» */
    fun shortDate(epochMs: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(epochMs).atZone(zone)
        return "${d.dayOfMonth} ${monthsShortGenitive[d.monthValue - 1]} ${d.year}"
    }

    /** «25 октября 2026» */
    fun longDate(epochMs: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(epochMs).atZone(zone)
        return "${d.dayOfMonth} ${monthsGenitive[d.monthValue - 1]} ${d.year}"
    }

    /** «16:05» */
    fun time(epochMs: Long, zone: ZoneId): String {
        val d = Instant.ofEpochMilli(epochMs).atZone(zone)
        return String.format(Locale.ROOT, "%02d:%02d", d.hour, d.minute)
    }

    /** «0:24», «12:05», «1:02:03» */
    fun duration(ms: Long): String {
        val total = (ms.coerceAtLeast(0) + 500) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }

    /** «940 Б», «12,6 КБ», «12,6 МБ», «1,2 ГБ» */
    fun size(bytes: Long): String {
        if (bytes < 1024) return "${bytes.coerceAtLeast(0)} Б"
        val units = arrayOf("КБ", "МБ", "ГБ", "ТБ")
        var value = bytes / 1024.0
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        val text = if (value >= 100) String.format(Locale.ROOT, "%.0f", value)
        else String.format(Locale.ROOT, "%.1f", value)
        return "${text.replace('.', ',')} ${units[unit]}"
    }

    /** Склонение: 1 файл, 2 файла, 5 файлов. */
    fun plural(n: Int, one: String, few: String, many: String): String {
        val mod100 = n % 100
        val mod10 = n % 10
        val word = when {
            mod100 in 11..14 -> many
            mod10 == 1 -> one
            mod10 in 2..4 -> few
            else -> many
        }
        return "$n $word"
    }
}
