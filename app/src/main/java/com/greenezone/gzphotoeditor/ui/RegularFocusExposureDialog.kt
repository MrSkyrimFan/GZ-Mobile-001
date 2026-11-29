package com.greenezone.gzphotoeditor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.greenezone.gzphotoeditor.editor.MAX_FOCUS_EXPOSURE_QUARTERS
import java.util.Locale
import kotlin.math.roundToInt

internal fun focusExposureLabel(quarterStops: Int): String =
    String.format(Locale.ROOT, "%+.2f EV", quarterStops / 4.0)

@Composable
internal fun RegularFocusExposureDialog(
    photoName: String, initialQuarterStops: Int, onCancel: () -> Unit, onApply: (Int) -> Unit
) {
    var quarters by remember(photoName, initialQuarterStops) { mutableIntStateOf(initialQuarterStops) }
    val maximum = MAX_FOCUS_EXPOSURE_QUARTERS / 4f
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Focus photo exposure") },
        text = {
            Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(photoName)
                Text("Match this photo to the reference exposure. Clipped source detail stays clipped.")
                Text(focusExposureLabel(quarters))
                Slider(value = quarters / 4f, onValueChange = {
                    quarters = (it * 4).roundToInt().coerceIn(-MAX_FOCUS_EXPOSURE_QUARTERS, MAX_FOCUS_EXPOSURE_QUARTERS)
                }, valueRange = -maximum..maximum, steps = MAX_FOCUS_EXPOSURE_QUARTERS * 2 - 1,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Focus exposure correction" }
                        .testTag("regular-focus-exposure-slider"))
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(quarters) },
                modifier = Modifier.testTag("regular-focus-exposure-apply")) { Text("Use correction") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}
