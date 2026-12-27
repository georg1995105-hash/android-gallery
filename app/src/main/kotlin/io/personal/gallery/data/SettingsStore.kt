package io.personal.gallery.data

import android.content.Context
import io.personal.gallery.ui.theme.GalleryColors
import io.personal.gallery.ui.theme.ManagementTheme
import androidx.core.content.edit
import io.personal.gallery.core.GridProfile
import io.personal.gallery.core.FolderVisit
import io.personal.gallery.core.SmartFolderOrder
import io.personal.gallery.core.SizeOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ViewerTool(val label: String) {
    SHARE("Поделиться"), FAVORITE("Избранное"), TRASH("В корзину"), EDIT("Изменить"), INFO("Сведения");

    companion object {
        fun decode(raw: String?): List<ViewerTool> {
            val saved = raw.orEmpty().split(',').mapNotNull { key -> entries.find { it.name == key } }
            return (saved + entries).distinct()
        }
    }
}

/** Небольшие настройки интерфейса. Хранятся только локально. */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    // The earlier app had a fixed graphite theme, without a saved selection.
    // Accept named legacy selections if present; never modify unrelated settings.
    init {
        val raw = prefs.getString("theme", null)
        val chosen = ManagementTheme.decode(raw)
        // Persist exactly the retired amber aliases once; all other existing
        // choices and an absent (default) theme key remain unchanged.
        if (raw?.lowercase(java.util.Locale.ROOT) in setOf("iris", "amber", "янтарь")) {
            prefs.edit { putString("theme", chosen.key) }
        }
        GalleryColors.select(chosen)
    }

    fun setTheme(value: ManagementTheme) {
        prefs.edit { putString("theme", value.key) }
        GalleryColors.select(value)
    }

    private val _viewerTools = MutableStateFlow(ViewerTool.decode(prefs.getString("viewer_tools_order", null)))
    val viewerTools: StateFlow<List<ViewerTool>> = _viewerTools
    fun setViewerTools(value: List<ViewerTool>) {
        if (value.size != ViewerTool.entries.size || value.toSet().size != value.size) return
        prefs.edit { putString("viewer_tools_order", value.joinToString(",") { it.name }) }
        _viewerTools.value = value.toList()
    }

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

    // Keep the existing saved key when expanding this preference to every media grid.
    private val _holdPreviewHome = MutableStateFlow(prefs.getBoolean("home_hold_preview", true))
    val holdPreviewHome: StateFlow<Boolean> = _holdPreviewHome

    fun setHoldPreviewHome(enabled: Boolean) {
        prefs.edit { putBoolean("home_hold_preview", enabled) }
        _holdPreviewHome.value = enabled
    }

    var lastTab: String?
        get() = prefs.getString("last_tab", null)
        set(value) = prefs.edit { putString("last_tab", value) }

    /** Автоматический запрос доступа — только при самом первом запуске, без навязчивых повторов. */
    var permissionAskedOnce: Boolean
        get() = prefs.getBoolean("permission_asked", false)
        set(value) = prefs.edit { putBoolean("permission_asked", value) }

    private val _smartFolders = MutableStateFlow(prefs.getBoolean("smart_folders", false))
    val smartFolders: StateFlow<Boolean> = _smartFolders
    private val _folderVisits = MutableStateFlow(SmartFolderOrder.read(prefs.getString("folder_visits", "").orEmpty()))
    val folderVisits: StateFlow<List<FolderVisit>> = _folderVisits

    fun setSmartFolders(enable: Boolean) {
        _smartFolders.value = enable
        prefs.edit { putBoolean("smart_folders", enable) }
    }

    fun openFolder(id: Long) {
        if (!_smartFolders.value) return
        val updated = SmartFolderOrder.record(_folderVisits.value, id, System.currentTimeMillis())
        _folderVisits.value = updated
        prefs.edit { putString("folder_visits", SmartFolderOrder.write(updated)) }
    }

    fun fileOrder(scope: String): SizeOrder =
        SizeOrder.entries.firstOrNull { it.name == prefs.getString("file_order_$scope", "") } ?: SizeOrder.DATE

    fun setFileOrder(scope: String, order: SizeOrder) {
        prefs.edit { putString("file_order_$scope", order.name) }
    }

    private fun key(p: GridProfile) = "columns_${p.name}"
}
