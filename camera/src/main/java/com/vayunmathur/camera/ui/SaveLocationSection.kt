package com.vayunmathur.camera.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vayunmathur.camera.R
import com.vayunmathur.camera.data.SafDocuments
import com.vayunmathur.camera.data.SaveTarget
import com.vayunmathur.library.ui.IconFolder
import com.vayunmathur.library.ui.OutlinedButton
import com.vayunmathur.library.ui.SettingsSection
import com.vayunmathur.library.ui.Text
import com.vayunmathur.library.ui.TextButton

@Composable
internal fun SaveLocationSection(
    saveTarget: SaveTarget,
    onChooseFolder: () -> Unit,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    var folderName by remember { mutableStateOf<String?>(null) }
    val treeUri = (saveTarget as? SaveTarget.SafTree)?.treeUri
    LaunchedEffect(treeUri) {
        folderName = treeUri?.let {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { SafDocuments.displayName(context.contentResolver, it) }.getOrNull()
            }
        }
    }
    SettingsSection(title = stringResource(R.string.settings_save_location)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                IconFolder()
                Text(
                    folderName ?: stringResource(R.string.settings_save_location_default),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onChooseFolder,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_save_location_choose),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(
                    onClick = onReset,
                    enabled = treeUri != null,
                    modifier = Modifier.padding(start = 4.dp),
                ) {
                    Text(
                        stringResource(R.string.settings_save_location_reset),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
