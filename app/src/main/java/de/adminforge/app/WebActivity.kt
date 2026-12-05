package de.adminforge.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.MenuItem
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import android.content.Intent
import android.content.Context
import android.content.SharedPreferences
import android.app.NotificationManager

class WebActivity : BaseActivity(), StatusPoller.Listener, NewsPoller.Listener {
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingSharedUris: List<Uri>? = null
    // Text shared into the app (ShareActivity); typed into the chosen service's text field.
    private var pendingSharedText: String? = null
    // Host of the service the user picked in ShareActivity; shared files only go to that site.
    private var sharedFilesHost: String? = null

    // <input type=file> support: without a WebChromeClient file chooser, upload services in the
    // catalog (Secure Upload, Image Upload, Send, SkySend, Airdrop, PDF tools) silently did nothing.
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // parseResult only reads getData(); pickers answering a multi-select input (the photo
        // picker, DocumentsUI) return the files in ClipData, so they never reached the page.
        val clip = result.data?.clipData
        val uris = if (result.resultCode == RESULT_OK && clip != null && clip.itemCount > 0) {
            (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }.toTypedArray()
        } else {
            WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        }
        fileChooserCallback?.onReceiveValue(uris)
        fileChooserCallback = null
    }


    private lateinit var prefs: SharedPreferences
    private var downloads: WebDownloads? = null

    // Camera, microphone and location for web services (video calls in OpenTalk/Matrix, GPS in
    // Wanderer/Dawarich). The WebView denies all of them unless the app grants them; only
    // adminForge pages and the catalog's own service hosts get them, and only after the
    // matching Android permission was given.
    private var onPermissionResult: (() -> Unit)? = null
    private val sitePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val then = onPermissionResult
        onPermissionResult = null
        then?.invoke()
    }

    private val trustedHosts: Set<String> by lazy {
        ServiceCatalog.load(this).flatMap { it.services }
            .mapNotNull { Uri.parse(it.link).host?.lowercase() }.toSet()
    }

    private fun isTrustedOrigin(origin: Uri?): Boolean {
        if (origin?.scheme != "https") return false
        val host = origin.host?.lowercase() ?: return false
        return host == "adminforge.de" || host.endsWith(".adminforge.de") || host in trustedHosts
    }

    private fun hasPermission(permission: String) =
        androidx.core.content.ContextCompat.checkSelfPermission(this, permission) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Asks for the missing Android permissions, then runs [then] (also when they were refused). */
    private fun withPermissions(permissions: List<String>, then: () -> Unit) {
        val missing = permissions.filterNot(::hasPermission)
        // One system dialog at a time; a second request is answered with what is granted now.
        if (missing.isEmpty() || onPermissionResult != null) {
            then()
            return
        }
        onPermissionResult = then
        sitePermissionLauncher.launch(missing.toTypedArray())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_web)

        prefs = getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        val url = intent.getStringExtra("URL") ?: "https://adminforge.de/"
        val webView = findViewById<WebView>(R.id.webview)
        if (savedInstanceState == null) {
            pendingSharedUris = androidx.core.content.IntentCompat
                .getParcelableArrayListExtra(intent, EXTRA_SHARED_URIS, Uri::class.java)
                ?.takeIf { it.isNotEmpty() }
            pendingSharedText = intent.getStringExtra(EXTRA_SHARED_TEXT)?.takeIf { it.isNotEmpty() }
            sharedFilesHost = Uri.parse(url).host
        }

        webView.overScrollMode = WebView.OVER_SCROLL_NEVER
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.databaseEnabled = true
        webView.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
        
        // Security Polish: Sandbox WebView
        webView.settings.allowFileAccess = false
        webView.settings.allowContentAccess = false

        // Performance Polish: Ensure smooth experience
        webView.settings.setSupportZoom(true)
        webView.settings.builtInZoomControls = false

        val imgHome = findViewById<ImageView>(R.id.img_home)
        val imgNews = findViewById<ImageView>(R.id.img_news)
        val imgStatus = findViewById<ImageView>(R.id.img_status)
        val imgDonate = findViewById<ImageView>(R.id.img_donate)

        fun updateNewsBadge() {
            val badge = findViewById<TextView>(R.id.news_badge)
            val unreadCount = prefs.getInt("unread_news_count", 0)
            if (unreadCount > 0) {
                badge.text = if (unreadCount > 99) "99+" else unreadCount.toString()
                badge.visibility = android.view.View.VISIBLE
            } else {
                badge.visibility = android.view.View.GONE
            }
        }

        fun updateStatusBadge() {
            val badge = findViewById<TextView>(R.id.status_badge) ?: return
            val offlineCount = prefs.getInt("offline_status_count", 0)
            if (offlineCount > 0) {
                badge.text = if (offlineCount > 99) "99+" else offlineCount.toString()
                badge.visibility = android.view.View.VISIBLE
            } else {
                badge.visibility = android.view.View.GONE
            }
        }

        fun updateBottomNavIcons(activeUrl: String?) {
            // Reset all to OUTLINE by default
            imgHome.setImageResource(R.drawable.ic_home_outline)
            imgNews.setImageResource(R.drawable.ic_news_outline)
            imgStatus.setImageResource(R.drawable.ic_status_outline)
            imgDonate.setImageResource(R.drawable.ic_donate_outline)

            val fromNews = intent.getBooleanExtra("FROM_NEWS", false)
            val fromHomeService = intent.getBooleanExtra("FROM_HOME_SERVICE", false)
            
            if (fromNews) {
                imgNews.setImageResource(R.drawable.ic_news)
            } else if (fromHomeService) {
                imgHome.setImageResource(R.drawable.ic_home)
            } else {
                activeUrl?.lowercase()?.let { urlL ->
                    when {
                        urlL.contains("/blog") || urlL.contains("news") -> imgNews.setImageResource(R.drawable.ic_news)
                        urlL.contains("status") -> imgStatus.setImageResource(R.drawable.ic_status)
                        urlL.contains("unterstuetzen") || urlL.contains("spenden") || urlL.contains("donate") -> imgDonate.setImageResource(R.drawable.ic_donate)
                        urlL.contains("home") -> imgHome.setImageResource(R.drawable.ic_home)
                    }
                }
            }
        }

        val webDownloads = WebDownloads(this, webView, ::isTrustedOrigin, trustedHosts, ::withPermissions)
        downloads = webDownloads
        webDownloads.currentPageUrl = url

        webView.webViewClient = object : WebViewClient() {
            // Kept current (incl. history.pushState) for the download bridge's origin check.
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                webDownloads.currentPageUrl = url
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                webDownloads.currentPageUrl = url
            }

            // A crashed or OOM-killed renderer would otherwise take the whole app down (API 26+).
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                if (!isFinishing) finish()
                return true
            }

            @Deprecated("Deprecated in Java", ReplaceWith("true"))
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    // Let the WebView navigate itself (return false) instead of re-issuing
                    // loadUrl: that dropped redirect semantics and duplicated history entries.
                    updateBottomNavIcons(url)
                    return false
                } else if (url.startsWith("blob:", ignoreCase = true)) {
                    // Same-origin object URLs (e.g. a generated file opened via a link): the
                    // WebView shows them or hands them to the DownloadListener (WebDownloads).
                    return false
                } else if (EXTERNAL_SCHEMES.any { url.startsWith("$it:", ignoreCase = true) }) {
                    // Only hand known schemes to other apps. Forwarding whatever a page asks for
                    // lets a compromised service page fire arbitrary implicit intents.
                    try {
                        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        view.context.startActivity(intent)
                    } catch (e: android.content.ActivityNotFoundException) {
                        // no app installed for this scheme
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                webDownloads.currentPageUrl = view?.url ?: url
                updateBottomNavIcons(url ?: view?.url)
                // Shared text goes only to the service the user picked, once.
                val text = pendingSharedText
                val host = url?.let { Uri.parse(it).host }
                if (text != null && view != null && host != null && host.equals(sharedFilesHost, ignoreCase = true)) {
                    pendingSharedText = null
                    view.evaluateJavascript(FILL_TEXT_JS.replace("__TEXT__", org.json.JSONObject.quote(text)), null)
                }
            }

            // Pages may embed web analytics (Matomo); block those sub-requests so nothing shown in
            // the app reports page views. Top-level navigations are never blocked.
            override fun shouldInterceptRequest(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): android.webkit.WebResourceResponse? {
                if (request == null || request.isForMainFrame) return null
                return TrackingBlocker.intercept(request.url)
            }
        }
        
        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                if (!isTrustedOrigin(request.origin)) {
                    request.deny()
                    return
                }
                val wanted = request.resources.mapNotNull {
                    when (it) {
                        android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE -> it to android.Manifest.permission.CAMERA
                        android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE -> it to android.Manifest.permission.RECORD_AUDIO
                        else -> null
                    }
                }
                if (wanted.isEmpty()) {
                    request.deny()
                    return
                }
                withPermissions(wanted.map { it.second }) {
                    val allowed = wanted.filter { hasPermission(it.second) }.map { it.first }
                    if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?
            ) {
                if (origin == null || callback == null) return
                if (!isTrustedOrigin(Uri.parse(origin))) {
                    callback.invoke(origin, false, false)
                    return
                }
                val fine = android.Manifest.permission.ACCESS_FINE_LOCATION
                val coarse = android.Manifest.permission.ACCESS_COARSE_LOCATION
                withPermissions(listOf(fine, coarse)) {
                    callback.invoke(origin, hasPermission(fine) || hasPermission(coarse), false)
                }
            }

            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = null
                // Files shared into the app answer the first picker directly.
                pendingSharedUris?.let { shared ->
                    pendingSharedUris = null
                    // Only the chosen service gets the files. If the user navigated elsewhere
                    // (link, redirect, SSO) first, drop them and show the normal picker instead.
                    val pageHost = view?.url?.let { Uri.parse(it).host }
                    if (pageHost == null || !pageHost.equals(sharedFilesHost, ignoreCase = true)) {
                        return@let
                    }
                    val multiple = params?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    filePathCallback?.onReceiveValue((if (multiple) shared else shared.take(1)).toTypedArray())
                    return true
                }
                fileChooserCallback = filePathCallback
                return try {
                    fileChooserLauncher.launch(params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).setType("*/*"))
                    true
                } catch (e: android.content.ActivityNotFoundException) {
                    fileChooserCallback = null
                    false
                }
            }
        }

        // Downloads: http(s) via DownloadManager with the page's cookies, blob:/data: through a
        // small JS bridge (WebDownloads); both end up in the public Download folder.
        webDownloads.install()

        // Back navigates within the page history first instead of closing the whole screen.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        webView.isNestedScrollingEnabled = true
        webView.loadUrl(url)
        updateBottomNavIcons(url)
        updateNewsBadge()
        updateStatusBadge()

        // Tabs below this screen are reused (CLEAR_TOP|SINGLE_TOP) instead of stacked again:
        // "Home" after opening an article from News used to land on News, a second News tab
        // stacked on the first, and "Home" closed the app when the page was opened via sharing.
        findViewById<LinearLayout>(R.id.btn_home).setOnClickListener {
            switchTab(Intent(this, MainActivity::class.java).addFlags(HOME_NAV_FLAGS))
        }
        findViewById<LinearLayout>(R.id.btn_news).setOnClickListener {
            switchTab(Intent(this, NewsActivity::class.java).addFlags(TAB_NAV_FLAGS))
        }
        findViewById<LinearLayout>(R.id.btn_status).setOnClickListener {
            switchTab(Intent(this, StatusActivity::class.java).addFlags(TAB_NAV_FLAGS))
        }
        findViewById<LinearLayout>(R.id.btn_donate).setOnClickListener {
            switchTab(Intent(this, DonateActivity::class.java).addFlags(TAB_NAV_FLAGS))
        }

    }

    // Pause/resume the page with the screen, so videos and calls stop when it is left.
    override fun onResume() {
        super.onResume()
        findViewById<WebView>(R.id.webview)?.onResume()
        StatusPoller.addListener(this)
        StatusPoller.start(this)
        NewsPoller.addListener(this)
        NewsPoller.start(this)
        // Try to update badges if resumed
        try {
            updateNewsBadge()
            updateStatusBadge()
        } catch (e: Exception) {}
    }

    private fun updateNewsBadge() {
        val newsBadge = findViewById<TextView>(R.id.news_badge) ?: return
        val unreadCount = prefs.getInt("unread_news_count", 0)
        if (unreadCount > 0) {
            newsBadge.text = if (unreadCount > 99) "99+" else unreadCount.toString()
            newsBadge.visibility = android.view.View.VISIBLE
        } else {
            newsBadge.visibility = android.view.View.GONE
        }
    }

    private fun updateStatusBadge() {
        val statusBadge = findViewById<TextView>(R.id.status_badge) ?: return
        val offlineCount = prefs.getInt("offline_status_count", 0)
        if (offlineCount > 0) {
            statusBadge.text = if (offlineCount > 99) "99+" else offlineCount.toString()
            statusBadge.visibility = android.view.View.VISIBLE
        } else {
            statusBadge.visibility = android.view.View.GONE
        }
    }

    override fun onPause() {
        super.onPause()
        findViewById<WebView>(R.id.webview)?.onPause()
        StatusPoller.removeListener(this)
        StatusPoller.stop()
        NewsPoller.removeListener(this)
        NewsPoller.stop()
    }

    override fun onDestroy() {
        downloads?.release()
        findViewById<WebView>(R.id.webview)?.let { web ->
            web.stopLoading()
            web.loadUrl("about:blank")
            (web.parent as? android.view.ViewGroup)?.removeView(web)
            web.destroy()
        }
        super.onDestroy()
    }

    override fun onStatusUpdated() {
        runOnUiThread {
            try {
                updateStatusBadge()
            } catch (e: Exception) {}
        }
    }

    override fun onNewsUpdated() {
        runOnUiThread {
            try {
                updateNewsBadge()
            } catch (e: Exception) {}
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu?): Boolean {
        menuInflater.inflate(R.menu.toolbar_menu, menu)
        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            val versionItem = menu?.findItem(R.id.action_version)
            versionItem?.title = "v" + pInfo.versionName

            // Show 'Open in Browser' icon only if in WebActivity
            menu?.findItem(R.id.action_open_browser)?.isVisible = true
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            R.id.action_open_browser -> {
                val webView = findViewById<android.webkit.WebView>(R.id.webview)
                val currentUrl = webView.url ?: intent.getStringExtra("URL")
                if (currentUrl != null) {
                    ServiceActions.openExternal(this, currentUrl)
                }
                true
            }
            R.id.action_website -> {
                ServiceActions.openExternal(this, "https://adminforge.de")
                true
            }
            R.id.action_forum -> {
                ServiceActions.openExternal(this, "https://community.adminforge.de")
                true
            }
            R.id.action_contact -> {
                ServiceActions.openExternal(this, "https://adminforge.de/kontakt/")
                true
            }
            R.id.action_update -> {
                UpdateChecker.checkForUpdateInteractive(this)
                true
            }
            R.id.action_settings_page -> {
                val intent = Intent(this, SettingsActivity::class.java)
                startActivity(intent)
                true
            }
            R.id.action_git -> {
                ServiceActions.openExternal(this, "https://git.adminforge.de/adminforge/android-app")
                true
            }
            R.id.action_version -> true
            else -> super.onOptionsItemSelected(item)
        }
    }

    companion object {
        /** Files shared into the app (ShareActivity); used to answer the page's first file picker. */
        const val EXTRA_SHARED_URIS = "SHARED_URIS"

        /** Text shared into the app (ShareActivity); filled into the page's first text field. */
        const val EXTRA_SHARED_TEXT = "SHARED_TEXT"

        // Waits up to ~10 s for the first visible text area (the services are single-page apps that
        // render their editor after load), sets its value through the native setter so Vue/React
        // notice it, and fires input/change. SkySend opens in file mode: there the "Note" tab and
        // then the "Text" block are selected first. The text is inserted as a JSON string literal.
        private const val FILL_TEXT_JS = """(function(t){var n=0;var step=0;var sky=location.hostname==='share.adminforge.de';
function btn(re){return [].slice.call(document.querySelectorAll('button')).filter(function(x){
return x.offsetParent!==null&&re.test((x.innerText||'').trim());})[0];}
function press(b){['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(ty){
b.dispatchEvent(new (ty.indexOf('pointer')===0?PointerEvent:MouseEvent)(ty,{bubbles:true,cancelable:true,button:0}));});}
var iv=setInterval(function(){n++;
var els=[].slice.call(document.querySelectorAll('textarea,[contenteditable="true"]')).filter(function(e){
return e.offsetParent!==null&&!e.disabled&&!e.readOnly;});var e=els[0];
if(!e){e=[].slice.call(document.querySelectorAll('input[type=url]')).filter(function(x){
return x.offsetParent!==null&&!x.disabled&&!x.readOnly;})[0];}
if(!e&&sky&&step===0&&n>=4){step=1;var a=btn(/^(Notiz|Note)\b/i);if(a){press(a);}}
else if(!e&&sky&&step===1&&n>=8){step=2;var b=btn(/^Text\b/i);if(b){press(b);}}
if(e){if(e.tagName==='TEXTAREA'||e.tagName==='INPUT'){Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value').set.call(e,t);}
else{e.textContent=t;}e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
e.focus();clearInterval(iv);}else if(n>60){clearInterval(iv);}},250);})(__TEXT__);"""

        /** Schemes the embedded pages may hand off to other apps. */
        private val EXTERNAL_SCHEMES = setOf(
            "tel", "mailto", "sms", "smsto", "geo", "matrix", "xmpp", "magnet"
        )
    }
}
