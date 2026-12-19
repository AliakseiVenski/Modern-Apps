package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vayunmathur.library.ui.CompactTouchTargets
import com.vayunmathur.library.ui.MaterialTheme
import com.vayunmathur.library.ui.Text

/**
 * One setting inside a [SettingsGroup]: a primary-coloured title with its control below. It is the
 * library's titled section with a tighter top gap so settings sit closer together.
 */
@Composable
internal fun SettingsItem(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 16.dp, end = 16.dp, top = 11.dp, bottom = 2.dp)
                .semantics { heading() },
        )
        CompactTouchTargets(size = 40.dp) {
            Column(modifier = Modifier.padding(bottom = 3.dp)) { content() }
        }
    }
}
