package com.sihiver.mqltv

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

object LauncherWallpaper {
    private const val TAG = "LauncherWallpaper"
    const val FILE_NAME = "launcher_wallpaper.jpg"
    const val BING_FILE_NAME = "launcher_wallpaper_bing.jpg"

    private const val PREFS = "mqltv_wallpaper"
    private const val KEY_SOURCE = "source"
    private const val KEY_BING_DATE = "bing_date"
    private const val KEY_BING_URL = "bing_url"

    const val SOURCE_CUSTOM = "custom"
    const val SOURCE_BING = "bing"

    private val BING_API_URLS = arrayOf(
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=en-IN",
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=zh-CN",
        "https://cn.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1",
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=ja-JP",
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=id-ID",
        "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=1&mkt=en-US"
    )

    private const val CHECK_INTERVAL_MS = 15 * 60 * 1000L
    private val sChecking = AtomicBoolean(false)
    @Volatile
    private var sLastCheckTime = 0L

    @Volatile
    private var sCachedBitmap: Bitmap? = null
    @Volatile
    private var sCachedTime = 0L

    interface WallpaperListener {
        fun onWallpaperChanged(newWallpaper: Bitmap)
    }

    private val sListeners = CopyOnWriteArrayList<WallpaperListener>()

    @JvmStatic
    fun addListener(listener: WallpaperListener) {
        if (!sListeners.contains(listener)) {
            sListeners.add(listener)
        }
    }

    @JvmStatic
    fun removeListener(listener: WallpaperListener) {
        sListeners.remove(listener)
    }

    @JvmStatic
    fun getCachedBitmap(): Bitmap? {
        val b = sCachedBitmap
        if (b != null && !b.isRecycled) {
            return b
        }
        return null
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    @JvmStatic
    fun getSource(context: Context?): String? {
        if (context == null) return null
        return try {
            prefs(context).getString(KEY_SOURCE, null)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun getFile(context: Context): File {
        return File(context.filesDir, FILE_NAME)
    }

    @JvmStatic
    fun getBingDate(context: Context): String? {
        return try {
            prefs(context).getString(KEY_BING_DATE, null)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun clear(context: Context): Boolean {
        sCachedBitmap = null
        return try {
            val f = getFile(context)
            val ok = !f.exists() || f.delete()
            if (ok) {
                try {
                    prefs(context).edit().putString(KEY_SOURCE, SOURCE_BING).apply()
                } catch (_: Exception) {}
                notifyChanged(context)
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun save(context: Context, input: InputStream): Boolean {
        sCachedBitmap = null
        val ok = saveToFile(context, input, FILE_NAME, markCustom = true)
        if (ok) {
            notifyChanged(context)
        }
        return ok
    }

    private fun saveToFile(context: Context, input: InputStream, fileName: String, markCustom: Boolean): Boolean {
        val out = File(context.filesDir, fileName)
        val tmp = File(context.filesDir, "$fileName.tmp")
        try {
            BufferedOutputStream(FileOutputStream(tmp)).use { bos ->
                val buf = ByteArray(16 * 1024)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    bos.write(buf, 0, n)
                }
                bos.flush()
            }
        } catch (_: Exception) {
            try { tmp.delete() } catch (_: Exception) {}
            return false
        }

        try {
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                FileInputStream(tmp).use { fis ->
                    BufferedOutputStream(FileOutputStream(out)).use { bos ->
                        fis.copyTo(bos)
                    }
                }
                try { tmp.delete() } catch (_: Exception) {}
            }
            if (markCustom) {
                try {
                    prefs(context).edit().putString(KEY_SOURCE, SOURCE_CUSTOM).apply()
                } catch (_: Exception) {}
            }
            return true
        } catch (_: Exception) {
            try { tmp.delete() } catch (_: Exception) {}
            return false
        }
    }

    @JvmStatic
    fun getBingFile(context: Context): File {
        return File(context.filesDir, BING_FILE_NAME)
    }

    @JvmStatic
    fun tryLoad(context: Context?): Bitmap? {
        if (context == null) return null

        val cached = getCachedBitmap()
        if (cached != null) {
            checkBingUpdateInBackground(context)
            return cached
        }

        val decoded = doLoad(context)
        if (decoded != null) {
            sCachedBitmap = decoded
            sCachedTime = SystemClock.elapsedRealtime()
        }
        return decoded
    }

    private fun doLoad(context: Context): Bitmap? {
        val src = getSource(context)

        if (SOURCE_CUSTOM == src) {
            try {
                val f = getFile(context)
                if (f.exists() && f.length() > 0) {
                    FileInputStream(f).use { fis ->
                        return decodeScaled(context, BufferedInputStream(fis))
                    }
                }
            } catch (_: Exception) {}
        }

        try {
            val f = getBingFile(context)
            if (f.exists() && f.length() > 0) {
                val mainThread = Looper.getMainLooper() == Looper.myLooper()
                if (!mainThread) {
                    Thread { ensureBingUpToDate(context) }.start()
                }
                FileInputStream(f).use { fis ->
                    return decodeScaled(context, BufferedInputStream(fis))
                }
            } else {
                val mainThread = Looper.getMainLooper() == Looper.myLooper()
                if (!mainThread) {
                    ensureBingUpToDate(context)
                } else {
                    Thread { ensureBingUpToDate(context) }.start()
                }
                if (f.exists() && f.length() > 0) {
                    FileInputStream(f).use { fis ->
                        return decodeScaled(context, BufferedInputStream(fis))
                    }
                }
            }
        } catch (_: Exception) {}

        try {
            val f = getFile(context)
            if (f.exists() && f.length() > 0) {
                FileInputStream(f).use { fis ->
                    return decodeScaled(context, BufferedInputStream(fis))
                }
            }
        } catch (_: Exception) {}

        return try {
            BitmapFactory.decodeResource(context.resources, R.drawable.launcher_wallpaper_fallback)
        } catch (_: Exception) {
            null
        }
    }

    private fun checkBingUpdateInBackground(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - sLastCheckTime < CHECK_INTERVAL_MS) return
        Thread { ensureBingUpToDate(context) }.start()
    }

    private fun ensureBingUpToDate(context: Context) {
        if (!sChecking.compareAndSet(false, true)) return
        try {
            val src = getSource(context)
            if (SOURCE_CUSTOM == src) return

            sLastCheckTime = SystemClock.elapsedRealtime()

            var fetchedJson: JSONObject? = null
            for (urlStr in BING_API_URLS) {
                var conn: HttpURLConnection? = null
                try {
                    val url = URL(urlStr)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        fetchedJson = JSONObject(body)
                        break
                    }
                } catch (_: Exception) {
                } finally {
                    conn?.disconnect()
                }
            }

            if (fetchedJson == null) return

            val images = fetchedJson.optJSONArray("images") ?: return
            if (images.length() == 0) return
            val img = images.getJSONObject(0)
            val date = img.optString("enddate", "")
            var imgUrl = img.optString("url", "")
            if (imgUrl.isBlank()) return
            if (!imgUrl.startsWith("http")) {
                imgUrl = "https://www.bing.com$imgUrl"
            }

            val savedDate = prefs(context).getString(KEY_BING_DATE, "")
            val targetFile = getBingFile(context)
            if (date == savedDate && targetFile.exists() && targetFile.length() > 0) {
                return
            }

            var downloadConn: HttpURLConnection? = null
            try {
                val url = URL(imgUrl)
                downloadConn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                if (downloadConn.responseCode in 200..299) {
                    val tmp = File(context.filesDir, "bing_tmp.jpg")
                    downloadConn.inputStream.use { input ->
                        FileOutputStream(tmp).use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (tmp.length() > 0) {
                        if (targetFile.exists()) targetFile.delete()
                        tmp.renameTo(targetFile)
                        prefs(context).edit()
                            .putString(KEY_BING_DATE, date)
                            .putString(KEY_BING_URL, imgUrl)
                            .apply()
                        notifyChanged(context)
                    }
                }
            } finally {
                downloadConn?.disconnect()
            }
        } catch (_: Exception) {
        } finally {
            sChecking.set(false)
        }
    }

    private fun notifyChanged(context: Context) {
        sCachedBitmap = null
        Thread {
            val bmp = tryLoad(context)
            if (bmp != null) {
                Handler(Looper.getMainLooper()).post {
                    for (l in sListeners) {
                        try {
                            l.onWallpaperChanged(bmp)
                        } catch (_: Exception) {}
                    }
                }
            }
        }.start()
    }

    private fun decodeScaled(context: Context, inputStream: InputStream): Bitmap? {
        return try {
            val bytes = inputStream.readBytes()
            val dm = context.resources.displayMetrics
            val maxW = Math.max(dm.widthPixels, dm.heightPixels)
            val maxH = Math.min(dm.widthPixels, dm.heightPixels)

            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)

            var sampleSize = 1
            while (opts.outWidth / (sampleSize * 2) >= maxW && opts.outHeight / (sampleSize * 2) >= maxH) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }
}

