package io.personal.gallery.ui.viewer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

/** Read-only system selection handles allow exact substrings even though OCR only detects line bounds. */
@Composable
internal fun PhotoTextPanel(
    value: TextFieldValue,
    onValue: (TextFieldValue) -> Unit,
    onCopy: (String) -> Unit,
    onAll: () -> Unit,
    onClose: () -> Unit,
    busy: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.navigationBarsPadding().padding(10.dp).widthIn(max = 530.dp).fillMaxWidth()
        .testTag("photo_text_panel"), shape = RoundedCornerShape(18.dp), color = Color(0xF2222528)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            BasicTextField(
                value = value, onValueChange = { if (it.text == value.text) onValue(it) }, readOnly = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White), maxLines = 4,
                modifier = Modifier.fillMaxWidth().padding(8.dp).testTag("photo_text_range"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onAll, enabled = !busy, modifier = Modifier.testTag("photo_text_all")) {
                    Text(if (busy) "Читаю…" else "Весь текст", color = Color.White)
                }
                TextButton(onClick = {
                    val range = value.selection
                    if (!range.collapsed) onCopy(value.text.substring(range.min, range.max))
                }, enabled = !value.selection.collapsed, modifier = Modifier.testTag("photo_text_copy")) {
                    Text("Копировать", color = Color.White)
                }
                TextButton(onClick = onClose, modifier = Modifier.testTag("photo_text_close")) { Text("Готово", color = Color.White) }
            }
        }
    }
}
