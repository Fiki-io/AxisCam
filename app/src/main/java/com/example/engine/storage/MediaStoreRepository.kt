package com.example.engine.storage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import com.example.engine.model.AxisEngineConstants
import com.example.engine.model.LastMediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PendingVideoEntry(
    val uri: Uri,
    val pfd: ParcelFileDescriptor,
    val legacyFile: File? = null,
)

class MediaStoreRepository(
    private val context: Context,
) {
    private val resolver = context.contentResolver

    suspend fun savePhotoJpegBytes(jpegBytes: ByteArray): Result<LastMediaItem> = withContext(Dispatchers.IO) {
        if (jpegBytes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty JPEG payload"))
        }
        val displayName = "AXIS_IMG_${timestampTag()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, AxisEngineConstants.MIME_JPEG)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/${AxisEngineConstants.MEDIA_SUBDIR}",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext Result.failure(IllegalStateException("Unable to create MediaStore image entry"))

        try {
            resolver.openOutputStream(uri)?.use { out ->
                out.write(jpegBytes)
                out.flush()
            } ?: throw IllegalStateException("Unable to open image output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }

            if (!verifyUriHasContent(uri)) {
                resolver.delete(uri, null, null)
                return@withContext Result.failure(IllegalStateException("Saved photo verification failed"))
            }

            Result.success(LastMediaItem(uri = uri, isVideo = false))
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.e(TAG, "Failed saving JPEG bytes", e)
            Result.failure(e)
        }
    }

    suspend fun saveStabilizedBitmap(bitmap: Bitmap): Result<LastMediaItem> = withContext(Dispatchers.IO) {
        val displayName = "AXIS_IMG_${timestampTag()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, AxisEngineConstants.MIME_JPEG)
            put(MediaStore.Images.Media.WIDTH, bitmap.width)
            put(MediaStore.Images.Media.HEIGHT, bitmap.height)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/${AxisEngineConstants.MEDIA_SUBDIR}",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext Result.failure(IllegalStateException("Unable to create MediaStore image entry"))

        try {
            var compressed = false
            resolver.openOutputStream(uri)?.use { out ->
                compressed = bitmap.compress(Bitmap.CompressFormat.JPEG, AxisEngineConstants.JPEG_QUALITY, out)
                out.flush()
            }
            if (!compressed) {
                throw IllegalStateException("JPEG compression returned false")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }

            if (!verifyUriHasContent(uri)) {
                resolver.delete(uri, null, null)
                return@withContext Result.failure(IllegalStateException("Saved stabilized photo verification failed"))
            }

            Result.success(LastMediaItem(uri = uri, isVideo = false))
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.e(TAG, "Failed saving stabilized bitmap", e)
            Result.failure(e)
        }
    }

    fun createPendingVideoEntry(): Result<PendingVideoEntry> {
        return try {
            val displayName = "AXIS_VID_${timestampTag()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, AxisEngineConstants.MIME_MP4)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(
                        MediaStore.Video.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_MOVIES}/${AxisEngineConstants.MEDIA_SUBDIR}",
                    )
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return Result.failure(IllegalStateException("Unable to create MediaStore video entry"))

            val pfd = resolver.openFileDescriptor(uri, "rw")
                ?: run {
                    resolver.delete(uri, null, null)
                    return Result.failure(IllegalStateException("Unable to open video file descriptor"))
                }
            Result.success(PendingVideoEntry(uri = uri, pfd = pfd))
        } catch (e: Exception) {
            Log.e(TAG, "Failed creating pending video entry", e)
            Result.failure(e)
        }
    }

    fun finalizeVideoEntry(entry: PendingVideoEntry): Result<LastMediaItem> {
        return try {
            runCatching { entry.pfd.close() }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(entry.uri, done, null, null)
            }
            if (!verifyUriHasContent(entry.uri)) {
                runCatching { resolver.delete(entry.uri, null, null) }
                return Result.failure(IllegalStateException("Recorded video is empty or unreadable"))
            }
            Result.success(LastMediaItem(uri = entry.uri, isVideo = true))
        } catch (e: Exception) {
            runCatching { resolver.delete(entry.uri, null, null) }
            Log.e(TAG, "Failed finalizing video entry", e)
            Result.failure(e)
        }
    }

    fun abortVideoEntry(entry: PendingVideoEntry) {
        runCatching { entry.pfd.close() }
        runCatching { resolver.delete(entry.uri, null, null) }
    }

    suspend fun loadLatestAxisMedia(): LastMediaItem? = withContext(Dispatchers.IO) {
        val latestPhoto = queryLatestMedia(isVideo = false)
        val latestVideo = queryLatestMedia(isVideo = true)
        when {
            latestPhoto == null && latestVideo == null -> null
            latestPhoto == null -> latestVideo?.first
            latestVideo == null -> latestPhoto.first
            latestVideo.second >= latestPhoto.second -> latestVideo.first
            else -> latestPhoto.first
        }
    }

    suspend fun loadThumbnail(item: LastMediaItem, sizePx: Int = 160): Bitmap? = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.loadThumbnail(item.uri, Size(sizePx, sizePx), null)
            } else if (item.isVideo) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, item.uri)
                    retriever.getFrameAtTime(0)
                } finally {
                    runCatching { retriever.release() }
                }
            } else {
                resolver.openInputStream(item.uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Thumbnail load failed: ${e.message}")
            null
        }
    }

    private fun queryLatestMedia(isVideo: Boolean): Pair<LastMediaItem, Long>? {
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DATE_ADDED,
        )
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
        val selectionArgs = arrayOf("AXIS_%")
        val sortOrder = "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        return try {
            resolver.query(collection, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
                    val dateAdded = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
                    val uri = ContentUris.withAppendedId(collection, id)
                    LastMediaItem(uri = uri, isVideo = isVideo) to dateAdded
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Latest media query skipped: ${e.message}")
            null
        }
    }

    private fun verifyUriHasContent(uri: Uri): Boolean {
        return try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.length > 0L
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun timestampTag(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private companion object {
        const val TAG = "AxisMediaStore"
    }
}
