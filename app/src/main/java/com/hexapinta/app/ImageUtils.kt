package com.hexapinta.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

object ImageUtils {
    fun decodeBitmapFromUri(context: Context, uri: Uri, maxSize: Int): Bitmap? {
        return try {
            val input: InputStream = context.contentResolver.openInputStream(uri) ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(input, null, opts)
            input.close()
            var inSampleSize = 1
            val maxDim = if (opts.outWidth > opts.outHeight) opts.outWidth else opts.outHeight
            while (maxDim / (inSampleSize * 2) > maxSize) {
                inSampleSize *= 2
            }
            val o2 = BitmapFactory.Options().apply { inSampleSize = inSampleSize }
            val fis2 = context.contentResolver.openInputStream(uri) ?: return null
            val bmp = BitmapFactory.decodeStream(fis2, null, o2)
            fis2.close()
            bmp
        } catch (e: Exception) {
            null
        }
    }

    fun saveBitmapPng(context: Context, bitmap: Bitmap, name: String): File? {
        return try {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: context.filesDir
            val folder = File(dir, "HexaPinta")
            folder.mkdirs()
            val file = File(folder, "$name.png")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            file
        } catch (e: Exception) {
            null
        }
    }

    fun saveBitmapPngToUri(context: Context, bitmap: Bitmap, uri: Uri): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } != null
        } catch (e: Exception) {
            false
        }
    }

    fun shareFile(context: Context, file: File, title: String = "Compartir imagen B"): android.content.Intent {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        return Intent.createChooser(intent, title)
    }

    fun a4SizePx(dpi: Int): IntArray {
        val mmPerInch = 25.4
        val w = (210.0 * dpi / mmPerInch).toInt()  // 2480 @ 300
        val h = (297.0 * dpi / mmPerInch).toInt()  // 3508 @ 300
        return intArrayOf(w, h)
    }

    fun mmToPx(mm: Float, dpi: Int): Float {
        return mm * dpi / 25.4f
    }
}
