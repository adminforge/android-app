package de.adminforge.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Service icons: memory cache, disk cache (files/icons) and a small download pool, shared by the
 * service list and launcher shortcuts.
 */
object IconCache {

    // Icons are shown at 48dp; capping download size and decoded resolution keeps a broken or
    // hostile image (huge file, decompression bomb) from exhausting memory.
    private const val MAX_BYTES = 1024 * 1024
    private const val MAX_PX = 256

    // ~1/16 of the heap for decoded icons, so re-rendering the list (search, pins, catalog
    // refresh) binds them instantly instead of decoding from disk again.
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // Fixed pool instead of one thread per card per render (that was ~80 threads per keystroke).
    private val pool = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())
    // Callbacks waiting for a URL that is already being loaded: one download per URL.
    private val inFlight = HashMap<String, MutableList<(Bitmap) -> Unit>>()

    // Cache key is the hash of the full URL, so a changed icon host or path invalidates the old
    // entry. Deliberately no file extension: BitmapFactory detects the format from the content,
    // while deriving an extension from the URL breaks for extensionless icon links.
    fun file(context: Context, url: String): File {
        val dir = File(context.filesDir, "icons")
        if (!dir.exists()) dir.mkdirs()
        val name = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, name)
    }

    /**
     * Binds the icon: synchronously from memory if possible, otherwise loads it in the pool and
     * calls [onLoaded] on the main thread. Must be called on the main thread.
     */
    fun load(context: Context, url: String, onLoaded: (Bitmap) -> Unit) {
        if (url.isBlank()) return
        memory.get(url)?.let { onLoaded(it); return }
        val waiting = inFlight[url]
        if (waiting != null) {
            waiting.add(onLoaded)
            return
        }
        inFlight[url] = mutableListOf(onLoaded)
        val appContext = context.applicationContext
        pool.execute {
            val bitmap = get(appContext, url)
            mainHandler.post {
                val callbacks = inFlight.remove(url) ?: return@post
                if (bitmap != null) callbacks.forEach { it(bitmap) }
            }
        }
    }

    /** Cached bitmap or null; never touches the network. */
    fun cached(context: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        memory.get(url)?.let { return it }
        val f = file(context, url)
        if (!f.exists()) return null
        val bitmap = try { decode(f.readBytes()) } catch (e: Throwable) { null }
        if (bitmap == null) f.delete() else memory.put(url, bitmap)
        return bitmap
    }

    /** Cached bitmap, otherwise downloads it. Blocking, call off the main thread. */
    fun get(context: Context, url: String): Bitmap? {
        cached(context, url)?.let { return it }
        if (!url.startsWith("https://")) return null
        return try {
            val conn = URL(url).openConnection()
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            val bytes = ServiceCatalog.readLimited(conn.getInputStream(), MAX_BYTES) ?: return null
            val bitmap = decode(bytes)
            // Only cache decodable images. A 200 response carrying an HTML error page would
            // otherwise be cached forever, leaving the icon permanently blank.
            if (bitmap != null) {
                writeAtomically(file(context, url), bytes)
                memory.put(url, bitmap)
            }
            bitmap
        } catch (e: Throwable) {
            null
        }
    }

    // Temp file + rename, so a concurrent cached() never reads (and then deletes) a half-written icon.
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + "." + Thread.currentThread().id + ".tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) tmp.delete()
        } catch (e: Exception) {
            tmp.delete()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_PX && bounds.outHeight / (sample * 2) >= MAX_PX) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
