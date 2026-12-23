package com.vayunmathur.camera.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import com.vayunmathur.library.log.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import com.vayunmathur.camera.platform.liveCaptureUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import com.vayunmathur.camera.Route
import com.vayunmathur.camera.platform.CameraMode
import com.vayunmathur.camera.platform.CameraViewModel
import com.vayunmathur.camera.platform.flipCamera
import com.vayunmathur.camera.platform.switchCameraMode
import com.vayunmathur.camera.platform.captureVideoSnapshot
import com.vayunmathur.camera.platform.startBurst
import com.vayunmathur.camera.platform.stopBurst
import com.vayunmathur.camera.platform.togglePauseRecording
import androidx.compose.ui.res.stringResource
import com.vayunmathur.camera.R
import com.vayunmathur.library.ui.ExternalIntents
import com.vayunmathur.library.ui.rememberMessenger
import com.vayunmathur.library.util.NavBackStack

/**
 * Shutter row, mode selector and bottom bar below the preview. Always stacked
 * in that order — rotating the phone never rearranges them (see
 * [captureControlsSideBySide]); only the icons inside rotate in place.
 */
@Composable
internal fun CameraBottomControls(
    state: CameraScreenState,
    viewModel: CameraViewModel,
    backStack: NavBackStack<Route>,
    onCaptureResult: ((Bitmap?) -> Unit)?,
    onCapture: () -> Unit,
    animatedRotation: Float,
    videoCaptureForResult: Boolean = false,
    secureMode: Boolean = false,
    onQuickSettingsClick: () -> Unit = {},
    quickSettingsOpen: Boolean = false,
) {
    val context = LocalContext.current
    val cameraMode = state.cameraMode

    // A last-capture URI can be stale (image deleted) or absent (nothing shot
    // this session). Verify it still resolves, else open the gallery collection;
    // wrap the whole launch so a missing image never crashes the app.
    val scope = rememberCoroutineScope()
    val onGallery: () -> Unit = {
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { viewModel.liveCaptureUri(state.lastCaptureUri) }.getOrNull()
            }
            runCatching {
                if (uri == null) {
                    com.vayunmathur.library.util.AppMessages.show(context.getString(R.string.gallery_nothing_to_show))
                    return@runCatching
                }
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = ClipData.newRawUri(null, uri)
                }
                try {
                    if (!ExternalIntents.launch(context, viewIntent)) {
                        throw ActivityNotFoundException("System gallery not found")
                    }
                } catch (_: ActivityNotFoundException) {
                    ExternalIntents.launch(context, Intent.createChooser(viewIntent, null))
                }
            }.onFailure { Log.status("CameraScreen", "Could not open image viewer", it) }
        }
    }
    // Mode switches rebind the session, which would stop an active recording:
    // gated in the ViewModel and explained here instead of silently killing the take.
    val messenger = rememberMessenger()
    val switchBlockedNote = stringResource(R.string.switch_blocked_while_recording)
    val onModeSelected: (CameraMode) -> Unit = { mode ->
        if ((state.isRecording || state.camera2Recording) && mode != cameraMode) messenger.show(switchBlockedNote)
        else viewModel.switchCameraMode(mode)
    }
    val onPickerChanged: (Boolean) -> Unit = { photo ->
        if (photo) {
            onModeSelected(CameraMode.PHOTO)
        } else {
            onModeSelected(CameraMode.VIDEO)
        }
    }

    val recordingActive = state.isRecording || state.camera2Recording
    val quickSettingsAvailable =
        (cameraMode == CameraMode.VIDEO || cameraMode == CameraMode.SLOW_MO ||
            cameraMode == CameraMode.TIMELAPSE) && !recordingActive

    // Never side-by-side on rotation: shutter, then modes, stacked below the
    // preview at every device rotation.
    CameraWideLayout(
        shutter = {
            CameraShutterPane(
                cameraMode = cameraMode,
                isRecording = state.isRecording,
                isCapturing = state.isCapturing,
                isSavingMedia = state.isSavingMedia,
                recordingPaused = state.recordingPaused,
                videoSnapshotSupported = state.videoSnapshotSupported,
                galleryBitmap = if (secureMode) null else state.galleryBitmap,
                onCaptureResult = onCaptureResult,
                onBurstStart = { viewModel.startBurst() },
                onBurstStop = { viewModel.stopBurst() },
                onCapture = onCapture,
                onPauseResume = { viewModel.togglePauseRecording() },
                onSnapshot = { viewModel.captureVideoSnapshot() },
                onFlipCamera = { viewModel.flipCamera() },
                onGallery = onGallery,
                iconRotation = animatedRotation,
                flipEnabled = !state.isBackCameraOnly,
                pauseSupported = !state.camera2Recording && !state.isSloMo,
                galleryEnabled = !secureMode,
            )
        },
        modes = {
            CameraModesPane(
                cameraMode = cameraMode,
                isPhotoType = state.isPhotoType,
                sloMoSupported = state.sloMoSupported,
                captureForResult = onCaptureResult != null,
                onModeSelected = onModeSelected,
                iconRotation = animatedRotation,
                onPickerChanged = onPickerChanged,
                onSettingsClick = { backStack.add(Route.Settings) },
                photoPickerEnabled = !videoCaptureForResult,
                videoPickerEnabled = onCaptureResult == null,
                settingsEnabled = !secureMode && !recordingActive,
                onQuickSettingsClick = if (quickSettingsAvailable) onQuickSettingsClick else null,
                quickSettingsSelected = quickSettingsOpen,
            )
        },
        sideBySide = captureControlsSideBySide(state.deviceRotation),
    )
}
