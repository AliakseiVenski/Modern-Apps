package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.vayunmathur.camera.R
import com.vayunmathur.camera.domain.CustomZoomStops
import com.vayunmathur.library.ui.AlertDialog
import com.vayunmathur.library.ui.OutlinedTextField
import com.vayunmathur.library.ui.Text
import com.vayunmathur.library.ui.TextButton

/** Small popup with one numeric field for a zoom ratio; Ok is enabled once the text is a valid ratio. */
@Composable
internal fun ZoomLevelDialog(
    onConfirm: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val ratio = CustomZoomStops.parse(text)
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_zoom_levels_dialog_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { value -> if (value.all { it.isDigit() || it == '.' || it == ',' }) text = value },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                label = { Text(stringResource(R.string.settings_zoom_levels_input_label)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    ratio?.let(onConfirm)
                },
                enabled = ratio != null,
            ) { Text(stringResource(R.string.settings_zoom_levels_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_zoom_levels_cancel)) }
        },
    )
}
