package com.vayunmathur.camera.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.vayunmathur.library.log.Log
import android.hardware.camera2.CameraManager
import android.util.Size
import com.vayunmathur.camera.data.mediaStoreRelativePath
import com.vayunmathur.camera.domain.LensFacing
import com.vayunmathur.camera.platform.camera2.CharacteristicsFacade
import com.vayunmathur.camera.platform.camera2.HighSpeedPlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Minimum fps that counts as true high-frame-rate; gallery thumbnail size. */
private const val HFR_MIN_FPS = 60
private const val THUMBNAIL_SIDE_PX = 96

/**
 * Probe whether the BACK lens supports true high-speed video. Runs once at startup.
 * Does not affect other modes' quality.
 */
internal suspend fun CameraViewModel.probeSloMoSupport(): Boolean {
    // Camera2 probe: the BACK lens offers a constrained high-speed
    // operating point (planner selection over the characteristics
    // snapshot). Runs off the startup path; the first preview frame
    // never waits on it.
    return withContext(Dispatchers.Default) {
        try {
            ensureLensesEnumerated()
            val manager = app.getSystemService(CameraManager::class.java)
                ?: return@withContext false
            val lensId = CharacteristicsFacade.resolveCamera2Id(manager, LensFacing.BACK)
                ?: return@withContext false
            val facade = CharacteristicsFacade.tryFromCameraManager(manager, lensId)
                ?: return@withContext false
            val selection = HighSpeedPlanner.select(facade.snapshot)
            selection != null && selection.captureFps >= HFR_MIN_FPS
        } catch (e: IllegalStateException) {
            Log.status("SloMo", "Slo-Mo probe failed", e)
            false
        } catch (e: IllegalArgumentException) {
            Log.status("SloMo", "Slo-Mo probe failed", e)
            false
        }
    }
}

internal fun isLiveMediaUri(resolver: android.content.ContentResolver, uri: Uri): Boolean {
    if (uri.authority != android.provider.MediaStore.AUTHORITY) return true
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return true
    return runCatching {
        resolver.query(
            uri,
            arrayOf(android.provider.MediaStore.MediaColumns.IS_TRASHED),
            null,
            null,
            null,
        )?.use { it.moveToFirst() && it.getInt(0) == 0 } ?: false
    }.getOrDefault(false)
}

/** Newest non-trashed photo/video whose MediaStore `RELATIVE_PATH` starts with [relativePath]. */
internal fun latestLiveMediaUri(resolver: android.content.ContentResolver, relativePath: String): Uri? {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return null
    val collection = android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
    return runCatching {
        resolver.query(
            collection,
            arrayOf(android.provider.MediaStore.Files.FileColumns._ID),
            "${android.provider.MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ? AND " +
                "${android.provider.MediaStore.MediaColumns.IS_TRASHED} = 0 AND " +
                "${android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)",
            arrayOf(
                "$relativePath%",
                android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            ),
            "${android.provider.MediaStore.MediaColumns.DATE_ADDED} DESC",
        )?.use { if (it.moveToFirst()) android.content.ContentUris.withAppendedId(collection, it.getLong(0)) else null }
    }.getOrNull()
}

/** [uri] when it still resolves to a live item, else the newest capture in the save folder. */
internal fun CameraViewModel.liveCaptureUri(uri: Uri?): Uri? =
    uri?.takeIf {
        runCatching { app.contentResolver.getType(it) }.getOrNull() != null &&
            isLiveMediaUri(app.contentResolver, it)
    }
        ?: latestLiveMediaUri(app.contentResolver, saveTargetMutable.value.mediaStoreRelativePath())

internal suspend fun CameraViewModel.loadThumbnail(uri: Uri?): Bitmap? = withContext(Dispatchers.IO) {
    liveCaptureUri(uri)?.let {
        try {
            app.contentResolver.loadThumbnail(it, Size(THUMBNAIL_SIDE_PX, THUMBNAIL_SIDE_PX), null)
        } catch (e: java.io.IOException) {
            // SAF document URIs may not support loadThumbnail — decode directly
            // without buffering whole files (videos can be gigabytes -> OOM).
            Log.status("CameraViewModel", "loadThumbnail failed; trying stream decode", e)
            val mime = runCatching { app.contentResolver.getType(it) }.getOrNull()
            if (mime != null && !mime.startsWith("image/")) return@withContext null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                app.contentResolver.openInputStream(it)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                val sample = sampleSizeFor(bounds.outWidth, bounds.outHeight, THUMBNAIL_SIDE_PX)
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                app.contentResolver.openInputStream(it)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            } catch (e2: java.io.IOException) {
                Log.status("CameraViewModel", "Failed to load gallery thumbnail", e2)
                null
            } catch (e2: SecurityException) {
                Log.status("CameraViewModel", "Failed to load gallery thumbnail", e2)
                null
            }
        } catch (e: SecurityException) {
            Log.status("CameraViewModel", "loadThumbnail failed", e)
            null
        }
    }
}

private fun sampleSizeFor(width: Int, height: Int, maxSide: Int): Int {
    if (width <= 0 || height <= 0) return 1
    var sample = 1
    while ((width / sample) > maxSide * 2 || (height / sample) > maxSide * 2) sample *= 2
    return sample
}
