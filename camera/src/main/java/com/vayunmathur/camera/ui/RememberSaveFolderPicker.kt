package com.vayunmathur.camera.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.camera.data.SafDocuments
import com.vayunmathur.camera.data.setSaveTreeUri
import com.vayunmathur.camera.platform.CameraViewModel
import com.vayunmathur.library.ui.rememberMessenger

/**
 * Returns the action that opens the save-folder picker. ACTION_OPEN_DOCUMENT_TREE is a hand-built
 * intent: the stock OpenDocumentTree contract doesn't set FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
 * which we need to keep the folder across restarts.
 */
@Composable
internal fun rememberSaveFolderPicker(viewModel: CameraViewModel): () -> Unit {
    val context = LocalContext.current
    val messenger = rememberMessenger()
    val error = stringResource(R.string.settings_save_location_error)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val treeUri: Uri? = result.data?.data
        if (result.resultCode == android.app.Activity.RESULT_OK && treeUri != null) {
            // Take only the modes the picker actually granted (an ungranted
            // mode throws and the pick is dropped), on the URI as returned;
            // setSaveTreeUri stores its tree form.
            val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val modeFlags = (result.data?.flags?.and(rw) ?: 0).takeIf { it != 0 } ?: rw
            if (SafDocuments.takePersistablePermission(context.contentResolver, treeUri, modeFlags)) {
                viewModel.setSaveTreeUri(treeUri)
            } else {
                messenger.show(error)
            }
        }
    }
    return {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }
        runCatching { picker.launch(intent) }.onFailure { messenger.show(error) }
    }
}
