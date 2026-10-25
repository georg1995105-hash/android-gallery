package io.personal.gallery.data

import android.content.Context
import androidx.core.content.edit
import io.personal.gallery.core.GridProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Небольшие настройки интерфейса. Хранятся только локально. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _columns = MutableStateFlow(
        GridProfile.entries.associateWith { p -> p.clamp(prefs.getInt(key(p), p.default)) },
    )
    val columns: StateFlow<Map<GridProfile, Int>> = _columns

    fun setColumns(profile: GridProfile, value: Int) {
        val v = profile.clamp(value)
        if (_columns.value[profile] == v) return
        prefs.edit { putInt(key(profile), v) }
        _columns.value = _columns.value + (profile to v)
    }

    var lastTab: String?
        get() = prefs.getString("last_tab", null)
        set(value) = prefs.edit { putString("last_tab", value) }

    /** Автоматический запрос доступа — только при самом первом запуске, без навязчивых повторов. */
    var permissionAskedOnce: Boolean
        get() = prefs.getBoolean("permission_asked", false)
        set(value) = prefs.edit { putBoolean("permission_asked", value) }

    private fun key(p: GridProfile) = "columns_${p.name}"
}
