package io.personal.gallery.ui.tools

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.personal.gallery.core.MediaItem
import io.personal.gallery.ui.common.EmptyState
import io.personal.gallery.ui.gallery.MediaCollectionScreen
import io.personal.gallery.ui.gallery.RevealState
import io.personal.gallery.ui.nav.LargeKind
import io.personal.gallery.ui.nav.MediaSource
import io.personal.gallery.ui.theme.GalleryColors

/** «Крупные файлы»: та же сетка, выделение и удаление, от самых больших; размер под каждой миниатюрой. */
@Composable
fun LargeFilesScreen(reveal: RevealState, onBack: () -> Unit, onOpen: (MediaSource, MediaItem) -> Unit, active: Boolean = true) {
    var kind by rememberSaveable { mutableStateOf(LargeKind.ALL) }
    // Size browsing and its preview do not need recognition. Give them CPU before background analysis.
    androidx.compose.runtime.DisposableEffect(Unit) {
        val resumeAnalysis = io.personal.gallery.data.smart.HeavyWork.begin()
        onDispose { resumeAnalysis() }
    }
    BackHandler(enabled = active, onBack = onBack)
    MediaCollectionScreen(
        source = MediaSource.Large(kind),
        title = "Крупные файлы",
        titleIcon = null,
        onBack = onBack,
        menu = emptyList(),
        onOpen = onOpen,
        reveal = reveal,
        header = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LargeKind.entries.forEach { k ->
                    FilterChip(
                        selected = k == kind,
                        onClick = { kind = k },
                        label = { Text(k.title) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = GalleryColors.Accent.copy(alpha = .25f),
                            labelColor = GalleryColors.PrimaryText,
                            selectedLabelColor = GalleryColors.PrimaryText,
                        ),
                        modifier = Modifier.testTag("large_${k.name.lowercase()}"),
                    )
                }
            }
        },
        empty = { EmptyState(Icons.Outlined.Inventory2, "Нет файлов", "В этом разделе нет файлов.") },
    )
}
