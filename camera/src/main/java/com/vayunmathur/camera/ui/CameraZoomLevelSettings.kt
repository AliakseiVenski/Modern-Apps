// DIALOG LOCAL EXCEPTION: ZoomLevelDialog is a read-only dialog for adding a custom zoom level; its
// confirm/dismiss simply updates the settings list with no navigation result to serialize into a route.

package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.CustomZoomStops
import com.vayunmathur.library.ui.AssistChip
import com.vayunmathur.library.ui.IconClear
import com.vayunmathur.library.ui.InputChip
import com.vayunmathur.library.ui.Text
import java.util.Locale

/**
 * The user's own zoom levels: the "Add +" chip (asks for a ratio relative to the 1x lens) and one chip
 * per level with a small cross; tapping a level removes it. The levels join the lens stops in the
 * viewfinder's zoom bar.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraZoomLevelSettings(
    stops: List<Float>,
    onStopsChange: (List<Float>) -> Unit,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    SettingsItem(title = stringResource(R.string.settings_zoom_levels)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            stops.forEach { stop ->
                InputChip(
                    selected = false,
                    onClick = { onStopsChange(CustomZoomStops.remove(stops, stop)) },
                    shape = SettingsChipShape,
                    label = { Text("%.1fx".format(Locale.ROOT, stop)) },
                    trailingIcon = {
                        IconClear(
                            modifier = Modifier.size(14.dp),
                            contentDescription = stringResource(R.string.settings_zoom_levels_remove),
                        )
                    },
                )
            }
            if (stops.size < CustomZoomStops.MAX_COUNT) {
                AssistChip(
                    onClick = { adding = true },
                    shape = SettingsChipShape,
                    label = { Text(stringResource(R.string.settings_zoom_levels_add)) },
                )
            }
        }
    }
    if (adding) {
        ZoomLevelDialog(
            onConfirm = { onStopsChange(CustomZoomStops.add(stops, it)) },
            onDismiss = { adding = false },
        )
    }
}
