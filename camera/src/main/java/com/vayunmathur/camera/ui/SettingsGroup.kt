package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vayunmathur.library.ui.MaterialTheme
import com.vayunmathur.library.ui.Surface
import com.vayunmathur.library.ui.Text

/** Settings chips are full pills (the Material 3 default is a small 8dp corner). */
internal val SettingsChipShape = CircleShape

internal val SettingsBackground = Color(0xFF202020)
internal val SettingsCard = Color(0xFF101010)

/**
 * One group of the settings screen: a title above a rounded "plate" (a dark card on the grey
 * settings background) that holds the group's controls ([SettingsItem]s and [SettingsToggleRow]s,
 * no dividers).
 */
@Composable
internal fun SettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
        )
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = SettingsCard,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(top = 1.dp, bottom = 13.dp), content = content)
        }
    }
}
