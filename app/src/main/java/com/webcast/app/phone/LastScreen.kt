package com.webcast.app.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import kotlin.concurrent.thread

/** The last TV picture seen on the mirror screen, shown on the home screen. */
object LastScreen {
    private const val FILE_NAME = "last_screen.jpg"

    private var url: String? = null
    private var bitmap: Bitmap? = null

    /** Returns the picture only if it shows [currentUrl]. */
    fun get(context: Context, currentUrl: String): Bitmap? {
        if (currentUrl.isEmpty()) return null
        if (url == null) {
            url = preferences(context).getString("url", "")
            bitmap = BitmapFactory.decodeFile(file(context).path)
        }
        return if (url == currentUrl) bitmap else null
    }

    fun put(context: Context, currentUrl: String, picture: Bitmap) {
        url = currentUrl
        bitmap = picture
        val appContext = context.applicationContext
        thread(name = "LastScreen") {
            try {
                file(appContext).outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                preferences(appContext).edit().putString("url", currentUrl).apply()
            } catch (_: java.io.IOException) {
                // The picture is only a convenience, so losing it is fine.
            }
        }
    }

    private fun file(context: Context) = File(context.cacheDir, FILE_NAME)

    private fun preferences(context: Context) = context.getSharedPreferences("last_screen", Context.MODE_PRIVATE)
}
