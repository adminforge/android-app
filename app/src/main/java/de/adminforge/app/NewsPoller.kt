package de.adminforge.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.util.Log
import com.google.gson.Gson
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object NewsPoller {
    private val handler = Handler(Looper.getMainLooper())
    private var activeActivities = 0
    private val listeners = mutableListOf<Listener>()
    private var isPolling = false
    private val gson = Gson()
    private val stopRunnable = Runnable {
        if (activeActivities <= 0) {
            isPolling = false
            handler.removeCallbacks(pollRunnable)
        }
    }

    interface Listener {
        fun onNewsUpdated()
        fun onNewsUpdateFailed() {}
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (activeActivities > 0) {
                performFetch()
                handler.postDelayed(this, 10 * 60 * 1000) // 10 minutes
            }
        }
    }

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun start(context: Context) {
        activeActivities++
        handler.removeCallbacks(stopRunnable)
        if (!isPolling) {
            isPolling = true
            appContext = context.applicationContext
            performFetch()
            handler.postDelayed(pollRunnable, 10 * 60 * 1000)
        } else if (needsRefreshOnOpen()) {
            // Polling already runs for another screen (tab switch): refresh if the last result
            // failed or is older than a minute, so News never sits on a spinner or old data.
            appContext = context.applicationContext
            performFetch()
        }
    }

    // Main thread only.
    private var fetching = false
    private var lastFetchOk = false
    private var lastFetchAt = 0L

    private fun needsRefreshOnOpen(): Boolean = !fetching &&
        (!lastFetchOk || android.os.SystemClock.elapsedRealtime() - lastFetchAt > REFRESH_ON_OPEN_MS)

    private const val REFRESH_ON_OPEN_MS = 60 * 1000L

    fun stop() {
        activeActivities--
        if (activeActivities <= 0) {
            activeActivities = 0
            // Delay the stop by 500ms to survive activity transitions (tab switches)
            handler.postDelayed(stopRunnable, 500)
        }
    }

    fun forceFetch(context: Context) {
        appContext = context.applicationContext
        performFetch()
    }

    private var appContext: Context? = null

    /**
     * Bumps the unread badge by counting items newer than the last-seen link, instead of by
     * feed length: adminforge.de/feed serves a fixed-size window (WordPress default), so once
     * the feed has more items than that window, its length never grows and the old count-based
     * comparison stopped detecting new articles at all.
     */
    // Synchronized + commit(): the background worker and the in-app poller can run this at the same
    // time (cold start); both would read the same last-seen link and add the new count twice.
    @Synchronized
    private fun updateUnreadCount(prefs: android.content.SharedPreferences, items: List<NewsItem>) {
        val newestLink = items.first().link
        val lastSeenLink = prefs.getString("last_seen_news_link", null)
        if (lastSeenLink == null) {
            // First fetch ever (or after this migration): establish the baseline without
            // retroactively counting the whole feed as unread.
            prefs.edit().putString("last_seen_news_link", newestLink).commit()
            return
        }
        if (newestLink == lastSeenLink) return

        // Count items ahead of the last-seen one. If it has scrolled out of the fetched window
        // entirely (more articles published than the window holds since the last check), this
        // naturally falls back to the full window size as a safe lower bound.
        val newCount = items.takeWhile { it.link != lastSeenLink }.size
        if (newCount > 0) {
            val currentUnread = prefs.getInt("unread_news_count", 0)
            prefs.edit()
                .putInt("unread_news_count", currentUnread + newCount)
                .putString("last_seen_news_link", newestLink)
                .commit()
        }
    }

    suspend fun performFetchSuspend(context: Context? = appContext): Boolean = withContext(Dispatchers.IO) {
        val ctx = context?.applicationContext ?: return@withContext false
        appContext = ctx
        val ok = fetch(ctx)
        withContext(Dispatchers.Main) {
            if (ok) listeners.forEach { it.onNewsUpdated() } else listeners.forEach { it.onNewsUpdateFailed() }
        }
        ok
    }

    private fun performFetch() {
        val ctx = appContext ?: return
        fetching = true
        lastFetchAt = android.os.SystemClock.elapsedRealtime()
        thread {
            val ok = fetch(ctx)
            handler.post {
                fetching = false
                lastFetchOk = ok
                if (ok) listeners.forEach { it.onNewsUpdated() } else listeners.forEach { it.onNewsUpdateFailed() }
            }
        }
    }

    /**
     * Fetches the feed and updates the cache; true if the cache is current afterwards. The request
     * is conditional: while nothing new was published the server answers 304 without a body, so
     * frequent checks stay cheap and new articles still show up right away. The cached list is
     * never cleared on errors, so the app keeps showing news while adminforge.de is unreachable.
     */
    private fun fetch(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)
        val hasCache = !prefs.getString("cached_news", null).isNullOrBlank()
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(FEED_URL).openConnection() as HttpURLConnection
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            if (hasCache) {
                prefs.getString(KEY_ETAG, null)?.let { connection.setRequestProperty("If-None-Match", ifNoneMatch(it)) }
                prefs.getString(KEY_LAST_MODIFIED, null)?.let { connection.setRequestProperty("If-Modified-Since", it) }
            }
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED && hasCache) return true
            if (code != HttpURLConnection.HTTP_OK) return false
            val items = connection.inputStream.use { parse(it) }
            if (items.isEmpty()) return false
            updateUnreadCount(prefs, items)
            prefs.edit()
                .putString("cached_news", gson.toJson(items))
                .putString(KEY_ETAG, connection.getHeaderField("ETag"))
                .putString(KEY_LAST_MODIFIED, connection.getHeaderField("Last-Modified"))
                .apply()
            true
        } catch (e: Exception) {
            Log.e("NewsPoller", "Error fetching news", e)
            false
        } finally {
            connection?.disconnect()
        }
    }

    // Apache's mod_deflate sends the gzip variant's ETag as "<tag>-gzip" but only recognises the
    // plain "<tag>" when it is sent back, so the feed was downloaded in full every time. Sending
    // both (a list is valid in If-None-Match) gets the 304 either way.
    private fun ifNoneMatch(etag: String): String {
        val m = Regex("^(W/)?\"(.*)-gzip\"$").find(etag) ?: return etag
        return etag + ", " + (m.groupValues[1]) + "\"" + m.groupValues[2] + "\""
    }

    private fun parse(inputStream: InputStream): List<NewsItem> {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(inputStream, null)
        var eventType = parser.eventType
        var insideItem = false
        var currentTitle = ""
        var currentLink = ""
        var currentDesc = ""
        var currentPubDate = ""
        var currentContentEncoded = ""
        val items = mutableListOf<NewsItem>()

        while (eventType != XmlPullParser.END_DOCUMENT) {
            if (eventType == XmlPullParser.START_TAG) {
                val name = parser.name.lowercase()
                if (name == "item") {
                    insideItem = true
                    currentTitle = ""; currentLink = ""; currentDesc = ""; currentPubDate = ""; currentContentEncoded = ""
                } else if (insideItem) {
                    try {
                        when (name) {
                            "title" -> currentTitle = parser.nextText()
                            "link" -> currentLink = parser.nextText()
                            "description" -> currentDesc = parser.nextText()
                            "encoded" -> currentContentEncoded = parser.nextText()
                            "pubdate" -> currentPubDate = parser.nextText()
                        }
                    } catch (e: Exception) {}
                }
            } else if (eventType == XmlPullParser.END_TAG && parser.name.lowercase() == "item") {
                insideItem = false
                var descToUse = if (currentDesc.isBlank()) currentContentEncoded else currentDesc
                descToUse = Html.fromHtml(descToUse, Html.FROM_HTML_MODE_LEGACY).toString().trim()
                items.add(NewsItem(currentTitle, currentPubDate, descToUse, currentLink))
            }
            eventType = parser.next()
        }
        return items
    }

    private const val FEED_URL = "https://adminforge.de/feed"
    private const val KEY_ETAG = "news_feed_etag"
    private const val KEY_LAST_MODIFIED = "news_feed_last_modified"
}
