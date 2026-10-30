package io.personal.gallery.ui.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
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

/**
 * Умный поиск: по содержимому (кот, машина, море, еда, документ…) и по тексту на фото. Строка поиска сверху,
 * клавиатура открывается сразу, результаты — по мере ввода. Индекс строится на телефоне в фоне и дополняется только
 * новыми и изменёнными снимками; поиск идёт по уже готовой части.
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
    val focusRequester = remember { FocusRequester() }

    BackHandler(onBack = onBack)
    LaunchedEffect(library.loaded, library.items) { if (library.loaded) indexer.start(library.items) }
    LaunchedEffect(Unit) { if (query.isEmpty()) runCatching { focusRequester.requestFocus() } }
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
        topBar = {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = GalleryColors.SurfaceElevated,
                modifier = Modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth().height(56.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("search_back")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Назад", tint = GalleryColors.PrimaryText)
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text("Поиск по фото и тексту на них", color = GalleryColors.MutedText, fontSize = 17.sp, maxLines = 1)
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = GalleryColors.PrimaryText, fontSize = 17.sp),
                            cursorBrush = SolidColor(GalleryColors.Accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).testTag("search_query"),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = ""; runCatching { focusRequester.requestFocus() } }, modifier = Modifier.testTag("search_clear")) {
                            Icon(Icons.Outlined.Close, "Очистить", tint = GalleryColors.SecondaryText)
                        }
                    } else {
                        Icon(Icons.Outlined.Search, null, tint = GalleryColors.MutedText, modifier = Modifier.padding(end = 16.dp))
                    }
                }
            }
        },
        header = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    !index.available -> Text("Поиск недоступен на этом устройстве", color = GalleryColors.SecondaryText, fontSize = 12.sp)
                    index.running -> {
                        LinearProgressIndicator(
                            progress = { if (index.total == 0) 0f else index.done / index.total.toFloat() },
                            color = GalleryColors.Accent, trackColor = GalleryColors.Divider,
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                        )
                        Text("Готовлю поиск: ${index.done} из ${index.total} новых фото" + if (searched) " · найдено ${ids.size}" else "",
                            color = GalleryColors.MutedText, fontSize = 12.sp, modifier = Modifier.testTag("search_progress"))
                    }
                    searched -> Text("Найдено: ${ids.size}", color = GalleryColors.MutedText, fontSize = 12.sp, modifier = Modifier.testTag("search_count"))
                }
            }
        },
        empty = {
            if (searched) EmptyState(Icons.Outlined.Search, "Ничего не найдено", "Попробуйте другое слово или текст с фото")
        },
    )
}
