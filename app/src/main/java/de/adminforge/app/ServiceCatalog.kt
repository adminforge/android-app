package de.adminforge.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Service catalog. The website's service API is the source of truth, so new or retired services
 * show up without an app release. The last good API response is cached; the copy bundled in
 * res/raw/services.json (a snapshot of the same API, refresh it before each release) is the
 * fallback for the first start and for when the API is unreachable.
 */
object ServiceCatalog {
    const val API_URL = "https://adminforge.de/api.php?path=services"
    private const val SITE = "https://adminforge.de/"
    private const val CACHE_FILE = "service_catalog.json"
    private const val ETAG_FILE = "service_catalog.etag"

    // A response with fewer services is treated as broken (e.g. a half-rendered WP page), so a
    // bad API answer can never wipe out the list.
    private const val MIN_SERVICES = 20
    // The real catalog is ~50 KB; anything far larger is not a catalog and must not exhaust memory.
    private const val MAX_BYTES = 2 * 1024 * 1024

    // Feature flags the website keeps as emoji in the WordPress service title.
    private const val FLAG_HA = "⚡"
    private val FLAG_ACCOUNT = listOf("🔐", "🔒")
    private const val FLAG_RECOMMENDED = "📢"
    private const val FLAG_SHUTDOWN = "⏳"

    /** Cached API copy if valid, otherwise the bundled snapshot. */
    fun load(context: Context): List<Category> {
        val english = isEnglish(context)
        cacheFile(context).takeIf { it.exists() }?.let { file ->
            parse(file.readText(), english)?.let { return it }
        }
        return try {
            val bundled = context.resources.openRawResource(R.raw.services).bufferedReader().use { it.readText() }
            parse(bundled, english) ?: emptyList()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * Fetches the catalog in the background. [onChanged] runs on the main thread whenever the API
     * returned a valid catalog; the caller compares it with what it shows (comparing with the cache
     * file instead missed updates when another screen instance had already written it). On
     * 304 Not Modified nothing is called: the cache already is the current catalog.
     */
    fun refresh(context: Context, onChanged: (List<Category>) -> Unit) {
        val appContext = context.applicationContext
        val english = isEnglish(context)
        thread {
            try {
                val file = cacheFile(appContext)
                val etagFile = File(appContext.filesDir, ETAG_FILE)
                // Conditional request: unchanged catalog -> 304 without a body. Only sent while a
                // cache exists, otherwise there would be nothing to fall back on.
                val etag = if (file.exists() && etagFile.exists()) etagFile.readText().trim() else ""
                val conn = URL(API_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                if (etag.isNotEmpty()) conn.setRequestProperty("If-None-Match", etag)
                var newEtag: String? = null
                val body = try {
                    if (conn.responseCode == HttpURLConnection.HTTP_NOT_MODIFIED && etag.isNotEmpty()) return@thread
                    if (conn.responseCode != 200) return@thread
                    newEtag = conn.getHeaderField("ETag")
                    String(readLimited(conn.inputStream, MAX_BYTES) ?: return@thread, Charsets.UTF_8)
                } finally {
                    conn.disconnect()
                }
                val categories = parse(body, english) ?: return@thread
                if (!file.exists() || file.readText() != body) {
                    // Write via temp file so a crash mid-write can't leave a truncated cache behind.
                    val tmp = File(file.parentFile, "$CACHE_FILE.${Thread.currentThread().id}.tmp")
                    tmp.writeText(body)
                    if (!tmp.renameTo(file)) tmp.delete()
                }
                // Remember the version of what is now cached (or forget it if the server sent none).
                if (newEtag.isNullOrBlank()) etagFile.delete() else etagFile.writeText(newEtag!!)
                Handler(Looper.getMainLooper()).post { onChanged(categories) }
            } catch (e: Throwable) {
                // Offline, API down or broken response: keep showing the cached/bundled catalog.
            }
        }
    }

    /** Parses the website API format; null if the data is unusable. */
    fun parse(json: String, english: Boolean): List<Category>? {
        return try {
            val categoriesJson = JSONObject(json).getJSONArray("categories")
            val categories = mutableListOf<Category>()
            var count = 0
            for (i in 0 until categoriesJson.length()) {
                val cat = categoriesJson.getJSONObject(i)
                val services = mutableListOf<Service>()
                val arr = cat.getJSONArray("services")
                for (j in 0 until arr.length()) {
                    val s = arr.getJSONObject(j)
                    val title = s.str("title")
                    val url = absolute(s.str("url"))
                    // Links open in the JavaScript-enabled WebView or other apps: https only.
                    if (title.isBlank() || !url.startsWith("https://")) continue
                    val moreInfo = s.str("moreInfo")
                    services.add(Service(
                        name = stripFlags(s.str("nameEn").takeIf { english && it.isNotBlank() } ?: title),
                        iconUrl = logoUrl(s.str("logo")),
                        description = s.str("descEn").takeIf { english && it.isNotBlank() } ?: s.str("desc"),
                        link = url,
                        detailUrl = if (moreInfo.isNotBlank()) SITE + "service-" + moreInfo else "",
                        highlyAvailable = title.contains(FLAG_HA),
                        needsAccount = FLAG_ACCOUNT.any { title.contains(it) },
                        recommended = title.contains(FLAG_RECOMMENDED),
                        shuttingDown = title.contains(FLAG_SHUTDOWN),
                        isNew = s.optBoolean("isNew", false)
                    ))
                }
                if (services.isEmpty()) continue
                count += services.size
                val name = cat.str("nameEn").takeIf { english && it.isNotBlank() } ?: cat.str("name")
                val icon = cat.str("icon")
                categories.add(Category(if (icon.isNotBlank()) "$icon $name" else name, services))
            }
            if (count < MIN_SERVICES) null else categories
        } catch (e: Throwable) {
            null
        }
    }

    /** Reads at most [max] bytes; null if the stream is longer (treated as invalid). */
    fun readLimited(input: java.io.InputStream, max: Int): ByteArray? = input.use { stream ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }

    private fun isEnglish(context: Context): Boolean =
        context.resources.configuration.locales[0].language != "de"

    private fun cacheFile(context: Context) = File(context.filesDir, CACHE_FILE)

    // optString() turns JSON null into the string "null"
    private fun JSONObject.str(key: String): String =
        if (isNull(key)) "" else optString(key, "").trim()

    // Absolute https URLs as they are; relative site paths ("service-ntp") under adminforge.de.
    // Anything else (other schemes like javascript:/intent:/file:, protocol-relative //host) is
    // dropped instead of being turned into a link.
    private fun absolute(url: String): String = when {
        url.startsWith("https://") -> url
        RELATIVE_PATH.matches(url) -> SITE + url.trimStart('/')
        else -> ""
    }

    private val RELATIVE_PATH = Regex("/?[A-Za-z0-9][A-Za-z0-9._~/-]*")

    // Same rules as the website: absolute URL or site asset path, else a file in assets/img/logos.
    // Absolute logo URLs must be https (no cleartext fetches, no odd schemes).
    private fun logoUrl(logo: String): String = when {
        logo.isBlank() -> ""
        WP_HOST.containsMatchIn(logo) -> WP_HOST.replace(logo, SITE)
        logo.startsWith("https://") -> logo
        logo.contains("://") || logo.startsWith("//") -> ""
        logo.startsWith("assets/") -> SITE + logo
        else -> SITE + "assets/img/logos/" + logo
    }

    // Older catalogs (bundled snapshot, caches from earlier API versions) list logos on the WordPress
    // host. adminforge.de serves the same /wp-content/uploads paths itself, so the app never needs to
    // contact backend.adminforge.de.
    private val WP_HOST = Regex("^https?://backend\\.adminforge\\.de/", RegexOption.IGNORE_CASE)

    private fun stripFlags(title: String): String =
        title.replace(Regex("[\\x{2300}-\\x{23FF}\\x{2600}-\\x{27BF}\\x{1F300}-\\x{1FAFF}\\x{FE0F}\\x{200D}]"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
}
