package com.yichao.evilgodxu.core.data.metadata

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import com.yichao.evilgodxu.core.model.RecentCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

public suspend fun loadRecentCovers(context: Context): List<RecentCover> = withContext(Dispatchers.IO) {
    val result = mutableListOf<RecentCover>()
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Images.Media._ID),
        null,
        null,
        "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
    )?.use { cursor ->
        val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        while (cursor.moveToNext() && result.size < 10) {
            val id = cursor.getLong(idIndex)
            val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
            if (context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                    BitmapFactory.decodeFileDescriptor(fd.fileDescriptor)?.apply { recycle() } != null
                } == true) {
                result += RecentCover(uri.toString(), id)
            }
        }
    }
    result
}
