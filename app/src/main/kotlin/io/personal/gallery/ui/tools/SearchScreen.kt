package io.personal.gallery.ui.tools

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.gallery.core.MediaItem
import io.personal.gallery.ui.common.EmptyState
import io.personal.gallery.ui.common.LocalAppContainer
import io.personal.gallery.ui.gallery.MediaCollectionScreen
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.theme.GalleryColors
import kotlinx.coroutines.delay

private val Suggestions = listOf("кот", "собака", "машина", "море", "еда", "документ", "чек", "скриншот", "закат", "цветы", "горы", "дети")

/**
 * Умный поиск: по содержимому (кот, машина, море, еда, документ…) и по тексту на фото. Индекс строится на телефоне
 * в фоне и дополняется только новыми и изменёнными снимками; поиск идёт по уже готовой части.
 */
@Composable
fun SearchScreen(reveal: RevealState, onBack: () -> Unit, onOpen: (MediaSource, MediaItem) -> Unit) {
    val container = LocalAppContainer.current
    val indexer = container.searchIndex
    val library by container.media.library.collectAsStateWithLifecycle()
    val index by indexer.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var ids by remember { mutableStateOf<List<Long>>(emptyList()) }
    var searched by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    LaunchedEffect(library.loaded, library.items) { if (library.loaded) indexer.start(library.items) }
    // Поиск по мере ввода (с паузой) и по мере роста индекса.
    LaunchedEffect(query, index.indexed) {
        if (query.isBlank()) { ids = emptyList(); searched = false; return@LaunchedEffect }
        delay(250)
        ids = indexer.search(query).map { it.id }
        searched = true
    }

    MediaCollectionScreen(
        source = MediaSource.Picked(ids),
        title = "Поиск",
        titleIcon = null,
        onBack = onBack,
        menu = emptyList(),
        onOpen = onOpen,
        reveal = reveal,
        sortable = false,
        header = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Кот, море, чек, текст на фото…") },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().testTag("search_query"),
                )
                if (query.isBlank()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Suggestions.forEach { s -> AssistChip(onClick = { query = s }, label = { Text(s) }, modifier = Modifier.testTag("search_hint_$s")) }
                    }
                }
                when {
                    !index.available -> Text("Модели поиска недоступны на этом устройстве", color = GalleryColors.SecondaryText, fontSize = 12.sp)
                    index.running -> {
                        Text("Индексация на телефоне: ${index.done} из ${index.total} новых фото — поиск уже работает по готовой части",
                            color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.testTag("search_progress"))
                        LinearProgressIndicator(progress = { if (index.total == 0) 0f else index.done / index.total.toFloat() }, modifier = Modifier.fillMaxWidth())
                    }
                    searched -> Text("Найдено: ${ids.size}", color = GalleryColors.SecondaryText, fontSize = 12.sp, modifier = Modifier.testTag("search_count"))
                }
            }
        },
        empty = {
            if (searched) EmptyState(Icons.Outlined.Search, "Ничего не найдено",
                "Ищу по содержимому (кот, машина, море, еда, документ, скриншот…) и по тексту на фото.")
        },
    )
}
