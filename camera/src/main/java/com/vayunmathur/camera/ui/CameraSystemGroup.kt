package com.vayunmathur.camera.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.camera.platform.camera2.VendorKeyMode
import com.vayunmathur.library.ui.SettingsDivider
import com.vayunmathur.library.ui.SettingsSwitchRow

/** The "System" group: the debug overlay and the per-key test rows of the Constant FPS request. */
@Composable
internal fun CameraSystemGroup(
    debugOverlayEnabled: Boolean,
    onDebugOverlayChange: (Boolean) -> Unit,
    vendorKeyModes: Map<String, VendorKeyMode>,
    onVendorKeyModeChange: (String, VendorKeyMode) -> Unit,
) {
    SettingsGroup(title = stringResource(R.string.settings_group_system)) {
        SettingsSwitchRow(
            title = stringResource(R.string.settings_debug_overlay),
            supportingText = stringResource(R.string.settings_debug_overlay_description),
            checked = debugOverlayEnabled,
            onCheckedChange = onDebugOverlayChange,
        )
        SettingsDivider()
        CameraVendorKeySettings(
            vendorKeyModes = vendorKeyModes,
            onVendorKeyModeChange = onVendorKeyModeChange,
        )
    }
}
