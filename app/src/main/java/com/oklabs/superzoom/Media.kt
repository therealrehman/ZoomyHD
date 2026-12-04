package com.oklabs.superzoom

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore

object Media {
    private fun newUri(ctx: Context, name: String): android.net.Uri? {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/OKLabsSuperZoom")
        }
        return ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
    }

    fun saveJpeg(ctx: Context, bytes: ByteArray, name: String): Boolean {
        val uri = newUri(ctx, name) ?: return false
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
        return true
    }

    fun saveBitmap(ctx: Context, bmp: Bitmap, name: String, quality: Int): Boolean {
        val uri = newUri(ctx, name) ?: return false
        ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) } ?: return false
        return true
    }
}
