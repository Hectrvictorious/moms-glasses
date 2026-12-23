package com.hectrvictorious.rehearse

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Base64
import com.hectrvictorious.rehearse.glasses.PictureWindow
import java.io.ByteArrayOutputStream

/** A picture from the web made to fit the Display, as a JPEG `data:` URI small enough to cross Bluetooth quickly. */
object PictureFit {
    fun uri(bytes: ByteArray): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= PictureWindow.WIDE || bounds.outHeight / (sample * 2) >= PictureWindow.HIGH) sample *= 2
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = minOf(1f, PictureWindow.WIDE.toFloat() / full.width, PictureWindow.HIGH.toFloat() / full.height)
        val w = (full.width * scale).toInt().coerceAtLeast(1)
        val h = (full.height * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        // Black is see-through on the Display: a drawing or a logo with a clear background gets a white one.
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(full, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        full.recycle()
        val jpeg = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
        out.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP)
    }

    private const val QUALITY = 65
}
