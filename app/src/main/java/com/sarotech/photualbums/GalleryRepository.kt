package com.sarotech.photualbums

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

class GalleryRepository(private val context: Context) {

    // 32MB memory cache for smooth gallery scrolling on 6GB RAM phones
    private val thumbCache = object : LruCache<Long, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }

    suspend fun loadAllPhotos(): List<GalleryPhoto> = withContext(Dispatchers.IO) {
        val list = mutableListOf<GalleryPhoto>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.DATE_ADDED
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "Photo_$id"
                val date = cursor.getLong(dateCol)
                val contentUri = ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    id
                )
                list.add(GalleryPhoto(id, contentUri, name, date))
            }
        }
        list
    }

    suspend fun decodeFastThumbnail(id: Long, uri: Uri, targetPx: Int = 340): Bitmap? = withContext(Dispatchers.IO) {
        thumbCache.get(id)?.let { return@withContext it }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return@withContext null

            var sample = 1
            val longest = max(w, h)
            while (longest / sample > targetPx * 2) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            if (bmp != null) {
                thumbCache.put(id, bmp)
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    suspend fun decodeForEdit(uri: Uri, maxDim: Int = 1280): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return@withContext null

            var sample = 1
            val longest = max(w, h)
            while (longest / sample > maxDim * 2) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@withContext null

            val curLongest = max(decoded.width, decoded.height)
            if (curLongest <= maxDim) return@withContext decoded
            val ratio = maxDim.toFloat() / curLongest.toFloat()
            val nw = max(1, (decoded.width * ratio).toInt())
            val nh = max(1, (decoded.height * ratio).toInt())
            val scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true)
            if (scaled !== decoded) {
                try { decoded.recycle() } catch (_: Exception) {}
            }
            scaled
        } catch (_: Exception) {
            null
        }
    }
}
