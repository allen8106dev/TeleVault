package com.allen.televault.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.allen.televault.domain.model.DevicePhoto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

class DeviceMediaRepository @Inject constructor(@param:ApplicationContext private val context: Context) {
    suspend fun photos(): List<DevicePhoto> = withContext(Dispatchers.IO) {
        fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        val images = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_IMAGES) else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        val videos = if (Build.VERSION.SDK_INT >= 33) granted(Manifest.permission.READ_MEDIA_VIDEO) else images
        val selected = Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        if (!images && !videos && !selected) return@withContext emptyList()
        val results = mutableListOf<DevicePhoto>()
        for ((uri, allowed) in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to (images || selected), MediaStore.Video.Media.EXTERNAL_CONTENT_URI to (videos || selected))) {
            if (!allowed) continue
            try {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN),
                    null, null, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { cursor ->
                    var count = 0
                    while (cursor.moveToNext() && count++ < 500) {
                        results.add(DevicePhoto(ContentUris.withAppendedId(uri, cursor.getLong(0)).toString(),
                            cursor.getString(1) ?: "Photo", cursor.getString(2) ?: "image/jpeg", cursor.getLong(6).takeIf { it > 0 } ?: (cursor.getLong(3) * 1000L), cursor.getLong(4), cursor.getLong(5) * 1000L))
                    }
                }
            } catch (_: SecurityException) { /* Access can be revoked while querying. */ }
        }
        results.sortedByDescending { it.createdAt }.take(500)
    }
}
