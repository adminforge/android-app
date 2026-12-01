package de.adminforge.app

import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * Blocks web analytics requests made by pages shown in the in-app browser.
 *
 * Several adminForge pages embed a self-hosted Matomo instance (cookieless, but still a page-view
 * counter). The app itself never tracks; this keeps it that way for pages it displays, which is
 * also what F-Droid's "Tracking" anti-feature review looks at. Matched:
 *  - analytics hosts: piwik.* / matomo.* / stats.* subdomains,
 *  - the standard Matomo/Piwik tracker files on any host,
 *  - adminforge.de's first-party Matomo proxy under /a/z.
 */
object TrackingBlocker {

    private const val TAG = "TrackingBlocker"

    private val TRACKER_HOST_PREFIXES = listOf("piwik.", "matomo.", "stats.")
    private val TRACKER_FILES = setOf("matomo.js", "matomo.php", "piwik.js", "piwik.php")
    private val FIRST_PARTY_PROXIES = mapOf("adminforge.de" to listOf("/a/z", "/a/z.js"))

    /** Pure matcher, separated from [Uri] so the rules stay easy to reason about. */
    fun isTracker(host: String?, path: String?): Boolean {
        val h = host?.lowercase() ?: return false
        val p = path ?: ""
        if (TRACKER_HOST_PREFIXES.any { h.startsWith(it) }) return true
        if (p.substringAfterLast('/').lowercase() in TRACKER_FILES) return true
        val proxyPaths = FIRST_PARTY_PROXIES[h.removePrefix("www.")] ?: return false
        return p in proxyPaths
    }

    /** Returns an empty response for tracker requests, or null to let the WebView load normally. */
    fun intercept(url: Uri?): WebResourceResponse? {
        if (url == null || !isTracker(url.host, url.path)) return null
        Log.i(TAG, "Blocked analytics request to ${url.host}")
        return WebResourceResponse(
            "text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(ByteArray(0))
        )
    }
}
