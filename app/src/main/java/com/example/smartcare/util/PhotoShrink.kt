package com.example.smartcare.util

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.core.graphics.scale
import com.example.smartcare.data.SmartCareUserError
import java.io.ByteArrayOutputStream
import kotlin.math.min

/**
 * Turns a photo from the gallery into a small square JPEG for a profile picture: upright, the
 * middle square, at most 512 x 512, about 50-150 KB. A phone photo is often 3-5 MB, so this keeps
 * uploads quick and the clinic's storage small.
 */
object PhotoShrink {

    const val SIZE = 512
    private const val QUALITY = 85

    /** The middle square of a width x height picture: left, top and side length. */
    fun centerSquare(width: Int, height: Int): Triple<Int, Int, Int> {
        val side = min(width, height)
        return Triple((width - side) / 2, (height - side) / 2, side)
    }

    /** How much to shrink while reading (1, 2, 4...) so the short side stays at least [target]. */
    fun sampleSize(width: Int, height: Int, target: Int = SIZE): Int {
        var sample = 1
        while (min(width, height) / (sample * 2) >= target) sample *= 2
        return sample
    }

    /** Must not run on the main thread (it reads and compresses the picture). */
    fun toJpeg(context: Context, uri: Uri): ByteArray {
        val picture = runCatching { decodeUpright(context, uri) }.getOrNull()
            ?: throw SmartCareUserError("That picture could not be opened. Please choose another one.")
        val (left, top, side) = centerSquare(picture.width, picture.height)
        val square = Bitmap.createBitmap(picture, left, top, side, side)
        val small = if (side > SIZE) square.scale(SIZE, SIZE) else square
        return ByteArrayOutputStream().use { out ->
            small.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
            out.toByteArray()
        }
    }

    // Android 7-8.1 only: the framework ExifInterface is enough to read which way the photo is
    // turned, and saves adding a library for these older phones.
    @SuppressLint("ExifInterface")
    private fun decodeUpright(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder turns the picture upright itself.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val sample = sampleSize(info.size.width, info.size.height)
                decoder.setTargetSize(info.size.width / sample, info.size.height / sample)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE // so it can be cropped and saved
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("unreadable")
        val degrees = resolver.openInputStream(uri)?.use { stream ->
            val exif = android.media.ExifInterface(stream)
            when (exif.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        if (degrees == 0f) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    }
}
