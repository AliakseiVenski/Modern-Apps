package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.platform.camera2.ConstantFpsVendorKeys
import com.vayunmathur.camera.platform.camera2.VendorKeyMode
import com.vayunmathur.library.ui.FilterChip
import com.vayunmathur.library.ui.Text

/**
 * One Stock / Flipped / Not sent row per tunable request key of the Constant FPS request (Flipped is
 * left out for keys with no opposite value). Not sent is always the last chip.
 */
@Composable
fun CameraVendorKeySettings(
    vendorKeyModes: Map<String, VendorKeyMode>,
    onVendorKeyModeChange: (String, VendorKeyMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsItem(title = stringResource(R.string.settings_constant_fps_keys), modifier = modifier) {
        Column {
            ConstantFpsVendorKeys.TUNABLE.forEach { (key, flippable) ->
                Text(key.substringAfterLast('.'), modifier = Modifier.padding(start = 16.dp, top = 8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(VendorKeyMode.STOCK, VendorKeyMode.FLIPPED, VendorKeyMode.NOT_SENT)
                        .filter { flippable || it != VendorKeyMode.FLIPPED }
                        .forEach { mode ->
                            FilterChip(
                                selected = mode == (vendorKeyModes[key] ?: VendorKeyMode.STOCK),
                                onClick = { onVendorKeyModeChange(key, mode) },
                                shape = SettingsChipShape,
                                label = {
                                    Text(
                                        stringResource(
                                            when (mode) {
                                                VendorKeyMode.STOCK -> R.string.constant_fps_key_stock
                                                VendorKeyMode.NOT_SENT -> R.string.constant_fps_key_not_sent
                                                VendorKeyMode.FLIPPED -> R.string.constant_fps_key_flipped
                                            }
                                        )
                                    )
                                },
                            )
                        }
                }
            }
        }
    }
}
