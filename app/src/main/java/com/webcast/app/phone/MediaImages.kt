package com.webcast.app.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.Executors

/** Thumbnails for the phone and screen-sized pictures for the TV. */
object MediaImages {
    private const val THUMBNAIL_SIZE = 320
    /** Slightly above 1080p, so photos stay sharp without slowing the TV down. */
    private const val TV_SIDE = 2560
    private const val TV_QUALITY = 90

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(3)
    private val thumbnails = object : LruCache<Uri, Bitmap>(48 * 1024) {
        override fun sizeOf(key: Uri, value: Bitmap): Int = value.byteCount / 1024
    }

    /** Fills [view] when ready, unless it shows another item by then. */
    fun showThumbnail(view: ImageView, item: AlbumItem) {
        view.tag = item.uri
        val cached = thumbnails.get(item.uri)
        view.setImageBitmap(cached)
        if (cached != null) return
        val context = view.context.applicationContext
        executor.execute {
            // Fast scrolling leaves many views behind before their turn comes.
            if (view.tag != item.uri) return@execute
            val bitmap = try { loadThumbnail(context, item) } catch (_: Exception) { null } ?: return@execute
            thumbnails.put(item.uri, bitmap)
            mainHandler.post { if (view.tag == item.uri) view.setImageBitmap(bitmap) }
        }
    }

    /** Blocking. Returns an upright JPEG that fits the TV. Also converts formats the TV may not open. */
    fun forTv(context: Context, uri: Uri): ByteArray {
        val bitmap = decode(context, uri, TV_SIDE)
        val out = ByteArrayOutputStream(1024 * 1024)
        bitmap.compress(Bitmap.CompressFormat.JPEG, TV_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun loadThumbnail(context: Context, item: AlbumItem): Bitmap? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
            context.contentResolver.loadThumbnail(item.uri, Size(THUMBNAIL_SIZE, THUMBNAIL_SIZE), null)
        item.isVideo -> {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, item.uri)
                retriever.frameAtTime?.let { frame ->
                    val scale = THUMBNAIL_SIZE.toFloat() / minOf(frame.width, frame.height)
                    Bitmap.createScaledBitmap(
                        frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true
                    )
                }
            } finally {
                retriever.release()
            }
        }
        else -> decode(context, item.uri, THUMBNAIL_SIZE)
    }

    private fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > maxSide) {
                    decoder.setTargetSize(
                        (info.size.width.toLong() * maxSide / longest).toInt().coerceAtLeast(1),
                        (info.size.height.toLong() * maxSide / longest).toInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (inSampleSize * 2) >= maxSide) inSampleSize *= 2
        }
        return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Cannot decode the photo")
    }
}
