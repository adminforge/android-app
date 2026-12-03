package de.adminforge.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.ExistingPeriodicWorkPolicy
import java.util.concurrent.TimeUnit
import android.content.Context
import android.content.SharedPreferences
import android.app.NotificationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities


class MainActivity : BaseActivity(), StatusPoller.Listener, NewsPoller.Listener {

    private lateinit var prefs: SharedPreferences
    private var allCategories: List<Category> = emptyList()
    private var renderCatalog: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)

        // One-time: drop icon caches written under an older naming scheme, so migrated icon URLs
        // are re-fetched instead of serving a stale logo.
        if (!prefs.getBoolean("icon_cache_v3_cleared", false)) {
            java.io.File(filesDir, "icons").deleteRecursively()
            prefs.edit().putBoolean("icon_cache_v3_cleared", true).apply()
        }

        // Pinned favorites are keyed by service link: carry pins over to moved detail pages and drop
        // pins of services that were removed from the catalog, so they don't linger as orphans.
        migratePinnedLinks()

        // Initialize Background Notifications
        NotificationHelper.createNotificationChannel(this)
        if (prefs.getBoolean("notifications_enabled", false)) {
            NotificationWorker.schedule(this)
            // Immediate background check; with notifications off it would only return early
            // (the in-app pollers below handle the screen's own refresh anyway).
            NotificationWorker.runOnce(this)
        }
        

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)

        val imgHome = findViewById<ImageView>(R.id.img_home)
        val imgNews = findViewById<ImageView>(R.id.img_news)
        val imgStatus = findViewById<ImageView>(R.id.img_status)
        val imgDonate = findViewById<ImageView>(R.id.img_donate)

        fun updateBottomNavIcons(activeKey: String) {
            // Reset all to OUTLINE
            imgHome.setImageResource(R.drawable.ic_home_outline)
            imgNews.setImageResource(R.drawable.ic_news_outline)
            imgStatus.setImageResource(R.drawable.ic_status_outline)
            imgDonate.setImageResource(R.drawable.ic_donate_outline)

            when (activeKey) {
                "home" -> imgHome.setImageResource(R.drawable.ic_home)
                "news" -> imgNews.setImageResource(R.drawable.ic_news)
                "status" -> imgStatus.setImageResource(R.drawable.ic_status)
                "donate" -> imgDonate.setImageResource(R.drawable.ic_donate)
            }
        }

        val container = findViewById<LinearLayout>(R.id.items_container)
        val searchBox = findViewById<android.widget.EditText>(R.id.search_box)
        val inflater = LayoutInflater.from(this)

        allCategories = ServiceCatalog.load(this)
        normalizePinnedLinks()

        fun getPinnedLinks(): Set<String> {
            return prefs.getStringSet("pinned_services", emptySet()) ?: emptySet()
        }

        // Forward declaration trick or just move them properly
        // In Kotlin, local functions can refer to each other if they are in the same block
        // but the compiler sometimes struggles with the order.
        
        var refreshListFunc: ((String) -> Unit)? = null

        fun renderServices(items: List<ListItem>) {
            container.removeAllViews()
            val pinnedLinks = getPinnedLinks()

            items.forEach { item ->
                when (item) {
                    is ListItem.CategoryItem -> {
                        val view = inflater.inflate(R.layout.item_category, container, false)
                        view.findViewById<TextView>(R.id.category_name).text = item.category.name
                        container.addView(view)
                    }
                    is ListItem.ServiceItem -> {
                        val view = inflater.inflate(R.layout.item_service, container, false)
                        val service = item.service
                        
                        view.findViewById<TextView>(R.id.service_name).text = service.name
                        view.findViewById<TextView>(R.id.service_description).text = service.description
                        bindBadges(view.findViewById(R.id.service_badges), service)
                        val iconView = view.findViewById<ImageView>(R.id.service_icon)
                        val pinBtn = view.findViewById<ImageView>(R.id.btn_pin)

                        val isPinned = pinnedLinks.contains(service.link)
                        pinBtn.setImageResource(if (isPinned) R.drawable.ic_pin else R.drawable.ic_pin_outline)
                        pinBtn.setColorFilter(if (isPinned) android.graphics.Color.parseColor("#FFD700") else android.graphics.Color.GRAY)
                        
                        pinBtn.setOnClickListener {
                            val pinned = getPinnedLinks().toMutableSet()
                            if (pinned.contains(service.link)) {
                                pinned.remove(service.link)
                            } else {
                                pinned.add(service.link)
                            }
                            prefs.edit().putStringSet("pinned_services", pinned).apply()
                            ShortcutHelper.updateFavorites(this, favoriteServices())

                            val currentQuery = searchBox.text.toString()
                            refreshListFunc?.invoke(currentQuery)
                        }
                        
                        // The URL in the tag lets reloadMissingIcons() retry it once the network is back.
                        iconView.tag = service.iconUrl
                        IconCache.load(this, service.iconUrl) { iconView.setImageBitmap(it) }

                        view.setOnClickListener { ServiceActions.openInApp(this, service.link) }
                        view.setOnLongClickListener {
                            ServiceActions.showMenu(this, service)
                            true
                        }
                        container.addView(view)
                    }
                }
            }
        }

        fun refreshList(query: String) {
            val lowercaseQuery = query.lowercase()
            val finalItems = mutableListOf<ListItem>()
            val pinnedLinks = getPinnedLinks()

            // 1. Handle Pinned Services (deduplicated, in case a link appears in two categories)
            val pinnedServices = mutableListOf<Service>()
            allCategories.forEach { cat ->
                cat.services.forEach { service ->
                    if (pinnedLinks.contains(service.link)) {
                        if (lowercaseQuery.isEmpty() || 
                            service.name.lowercase().contains(lowercaseQuery) || 
                            service.description.lowercase().contains(lowercaseQuery)) {
                            pinnedServices.add(service)
                        }
                    }
                }
            }

            val uniquePinned = pinnedServices.distinctBy { it.link }
            pinnedServices.clear()
            pinnedServices.addAll(uniquePinned)
            if (pinnedServices.isNotEmpty()) {
                finalItems.add(ListItem.CategoryItem(Category(getString(R.string.category_favorites), pinnedServices)))
                pinnedServices.forEach { finalItems.add(ListItem.ServiceItem(it)) }
            }

            // 2. Handle Regular Categories
            if (lowercaseQuery.isEmpty()) {
                allCategories.forEach { category: Category ->
                    finalItems.add(ListItem.CategoryItem(category))
                    category.services.forEach { service: Service ->
                        finalItems.add(ListItem.ServiceItem(service))
                    }
                }
            } else {
                allCategories.forEach { category: Category ->
                    val matchingServices: List<Service> = category.services.filter { service: Service ->
                        service.name.lowercase().contains(lowercaseQuery) || 
                        service.description.lowercase().contains(lowercaseQuery) 
                    }
                    if (matchingServices.isNotEmpty()) {
                        finalItems.add(ListItem.CategoryItem(category))
                        matchingServices.forEach { service: Service ->
                            finalItems.add(ListItem.ServiceItem(service))
                        }
                    }
                }
            }
            renderServices(finalItems)
        }
        
        refreshListFunc = ::refreshList
        renderCatalog = { refreshList(searchBox.text.toString()) }

        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            // Debounced: re-inflating ~80 cards on every keystroke made typing janky on slow devices.
            private val pending = Runnable { refreshList(searchBox.text.toString()) }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchBox.removeCallbacks(pending)
                searchBox.postDelayed(pending, 150)
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        // Initial render
        refreshList("")
        ShortcutHelper.updateFavorites(this, favoriteServices())

        // Pull the current catalog from the website; re-render only if it changed.
        ServiceCatalog.refresh(this) { categories ->
            if (isFinishing || isDestroyed || categories == allCategories) return@refresh
            allCategories = categories
            normalizePinnedLinks()
            renderCatalog?.invoke()
            ShortcutHelper.updateFavorites(this, favoriteServices())
        }

        // Only for a fresh launch: after process death the restored intent still carries the
        // shortcut extra and would open the service again.
        if (savedInstanceState == null) handleOpenUrl(intent)

        val scrollView = findViewById<android.widget.ScrollView>(R.id.scrollView) ?: null

        findViewById<android.widget.LinearLayout>(R.id.btn_home).setOnClickListener {
            updateBottomNavIcons("home")
            scrollView?.smoothScrollTo(0, 0)
        }
        findViewById<LinearLayout>(R.id.btn_news).setOnClickListener {
            updateBottomNavIcons("news")
            
            // Clear unread count when clicking news
            prefs.edit().putInt("unread_news_count", 0).apply()
            
            // Clear Notification Badge
            try {
                val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.cancel(100)
            } catch (e: Exception) {}
            
            updateNewsBadge()
            
            val intent = Intent(this, NewsActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            startActivity(intent)
        }
        findViewById<LinearLayout>(R.id.btn_status).setOnClickListener {
            updateBottomNavIcons("status")
            val intent = Intent(this, StatusActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            startActivity(intent)
        }
        findViewById<LinearLayout>(R.id.btn_donate).setOnClickListener {
            updateBottomNavIcons("donate")
            val intent = Intent(this, DonateActivity::class.java)
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            startActivity(intent)
        }
        // Initial state
        updateBottomNavIcons("home")

        // Explicitly set navigation labels from resources to ensure localization
        findViewById<TextView>(R.id.txt_home)?.text = getString(R.string.nav_home)
        findViewById<TextView>(R.id.txt_news)?.text = getString(R.string.nav_news)
        findViewById<TextView>(R.id.txt_status)?.text = getString(R.string.nav_status)
        findViewById<TextView>(R.id.txt_donate)?.text = getString(R.string.nav_donate)

        if (intent.getBooleanExtra("FOCUS_SEARCH", false)) {
            searchBox.post {
                searchBox.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(searchBox, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }

    }

    // Icons that failed to load (e.g. the app was started offline) stay empty; nothing would
    // retry them until the list is rendered again. Watch the default network and fill in empty
    // icons once it has validated internet access.
    private var lastValidatedNetwork: Network? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return
            runOnUiThread {
                // Capabilities change often (signal strength etc.); act once per network.
                if (network == lastValidatedNetwork || isFinishing || isDestroyed) return@runOnUiThread
                lastValidatedNetwork = network
                reloadMissingIcons()
            }
        }

        override fun onLost(network: Network) {
            runOnUiThread { if (network == lastValidatedNetwork) lastValidatedNetwork = null }
        }
    }

    private fun reloadMissingIcons() {
        val container = findViewById<LinearLayout>(R.id.items_container) ?: return
        for (i in 0 until container.childCount) {
            val iconView = container.getChildAt(i).findViewById<ImageView>(R.id.service_icon) ?: continue
            val url = iconView.tag as? String ?: continue
            if (iconView.drawable == null && url.isNotBlank()) {
                IconCache.load(this, url) { iconView.setImageBitmap(it) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        try {
            getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            // Registration can fail on some devices (callback limit); icons then load on the next render.
        }
    }

    override fun onStop() {
        super.onStop()
        lastValidatedNetwork = null
        try {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
        } catch (e: Exception) {
        }
    }

    override fun onStatusUpdated() {
        runOnUiThread { updateStatusBadge() }
    }

    override fun onNewsUpdated() {
        runOnUiThread { updateNewsBadge() }
    }

    private fun updateNewsBadge() {
        val badge = findViewById<TextView>(R.id.news_badge)
        val unreadCount = prefs.getInt("unread_news_count", 0)
        if (unreadCount > 0) {
            badge.text = if (unreadCount > 99) "99+" else unreadCount.toString()
            badge.visibility = android.view.View.VISIBLE
        } else {
            badge.visibility = android.view.View.GONE
        }
    }

    private fun updateStatusBadge() {
        val badge = findViewById<TextView>(R.id.status_badge) ?: return
        val offlineCount = prefs.getInt("offline_status_count", 0)
        if (offlineCount > 0) {
            badge.text = if (offlineCount > 99) "99+" else offlineCount.toString()
            badge.visibility = android.view.View.VISIBLE
        } else {
            badge.visibility = android.view.View.GONE
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenUrl(intent)
        // Home now reuses this instance (see HOME_NAV_FLAGS), so the search-focus request
        // from other screens arrives here instead of in onCreate.
        if (intent.getBooleanExtra("FOCUS_SEARCH", false)) {
            val searchBox = findViewById<android.widget.EditText>(R.id.search_box)
            searchBox.post {
                searchBox.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(searchBox, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        StatusPoller.addListener(this)
        StatusPoller.start(this)
        NewsPoller.addListener(this)
        NewsPoller.start(this)
        updateNewsBadge()
        updateStatusBadge()
        
        // Ensure Home is highlighted when returning from WebActivity
        val imgHome = findViewById<ImageView>(R.id.img_home)
        val imgNews = findViewById<ImageView>(R.id.img_news)
        val imgStatus = findViewById<ImageView>(R.id.img_status)
        val imgDonate = findViewById<ImageView>(R.id.img_donate)

        imgHome.setImageResource(R.drawable.ic_home)
        imgNews.setImageResource(R.drawable.ic_news_outline)
        imgStatus.setImageResource(R.drawable.ic_status_outline)
        imgDonate.setImageResource(R.drawable.ic_donate_outline)
    }

    override fun onPause() {
        super.onPause()
        StatusPoller.removeListener(this)
        StatusPoller.stop()
        NewsPoller.removeListener(this)
        NewsPoller.stop()
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.toolbar_menu, menu)
        
        // Explicitly set menu titles from resources to ensure localization
        menu.findItem(R.id.action_open_browser)?.title = getString(R.string.menu_open_browser)
        menu.findItem(R.id.action_settings_page)?.title = getString(R.string.title_settings)
        menu.findItem(R.id.action_website)?.title = getString(R.string.menu_website)
        menu.findItem(R.id.action_forum)?.title = getString(R.string.menu_forum)
        menu.findItem(R.id.action_contact)?.title = getString(R.string.menu_contact)
        menu.findItem(R.id.action_git)?.title = getString(R.string.menu_git)
        menu.findItem(R.id.action_dns_setup)?.title = getString(R.string.dns_setup)

        try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            val versionItem = menu.findItem(R.id.action_version)
            versionItem?.title = "v" + pInfo.versionName
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_search -> {
                val searchBox = findViewById<android.widget.EditText>(R.id.search_box)
                searchBox.requestFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(searchBox, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                val scrollView = findViewById<android.widget.ScrollView>(R.id.scrollView)
                scrollView?.smoothScrollTo(0, 0)
                true
            }
            R.id.action_forum -> {
                ServiceActions.openExternal(this, "https://community.adminforge.de")
                true
            }
            R.id.action_website -> {
                ServiceActions.openExternal(this, "https://adminforge.de")
                true
            }
            R.id.action_contact -> {
                ServiceActions.openExternal(this, "https://adminforge.de/kontakt/")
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
            R.id.action_update -> {
                UpdateChecker.checkForUpdateInteractive(this)
                true
            }
            R.id.action_dns_setup -> {
                ServiceActions.showDnsSetup(this)
                true
            }
            R.id.action_version -> true
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun migratePinnedLinks() {
        val pinned = prefs.getStringSet("pinned_services", null) ?: return
        val moved = mapOf(
            "https://adminforge.de/services/stun-server/" to "https://adminforge.de/service-stun-server",
            "https://adminforge.de/services/ntp/" to "https://adminforge.de/service-ntp",
            "https://adminforge.de/services/mollysocket/" to "https://adminforge.de/service-mollysocket",
            "https://adminforge.de/services/languagetool/" to "https://adminforge.de/service-languagetool"
        )
        val removed = setOf("https://lingva.adminforge.de/", "https://sync.adminforge.de")
        val migrated = pinned.filterNot { it in removed }.map { moved[it] ?: it }.toSet()
        if (migrated != pinned) prefs.edit().putStringSet("pinned_services", migrated).apply()
    }

    private fun favoriteServices(): List<Service> {
        val pinned = prefs.getStringSet("pinned_services", emptySet()) ?: emptySet()
        return allCategories.flatMap { it.services }.filter { it.link in pinned }.distinctBy { it.link }
    }

    /** Re-keys pins whose link only differs from the catalog link by a trailing slash. */
    private fun normalizePinnedLinks() {
        val pinned = prefs.getStringSet("pinned_services", null) ?: return
        val byKey = allCategories.flatMap { it.services }.associate { it.link.trimEnd('/') to it.link }
        val normalized = pinned.map { byKey[it.trimEnd('/')] ?: it }.toSet()
        if (normalized != pinned) prefs.edit().putStringSet("pinned_services", normalized).apply()
    }

    /** Launcher shortcuts arrive here; only catalog links are followed (this activity is exported). */
    private fun handleOpenUrl(intent: Intent?) {
        // Relaunched from recents: the task's original shortcut intent comes back; don't reopen.
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val url = intent.getStringExtra(ShortcutHelper.EXTRA_OPEN_URL) ?: return
        intent.removeExtra(ShortcutHelper.EXTRA_OPEN_URL)
        val service = allCategories.flatMap { it.services }.firstOrNull { it.link.trimEnd('/') == url.trimEnd('/') }
        if (service != null) {
            ServiceActions.openInApp(this, service.link)
        } else {
            android.widget.Toast.makeText(this, R.string.shortcut_service_gone, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun bindBadges(group: com.google.android.material.chip.ChipGroup, service: Service) {
        group.removeAllViews()
        fun badge(text: String, color: String, tint: String? = null, onClick: (() -> Unit)? = null) {
            val tv = TextView(this)
            tv.text = text
            tv.textSize = 11f
            tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
            tv.setTextColor(android.graphics.Color.parseColor(color))
            val pad = (resources.displayMetrics.density * 7).toInt()
            tv.setPadding(pad, pad / 3, pad, pad / 3)
            val bg = androidx.core.content.ContextCompat.getDrawable(this, R.drawable.bg_service_badge)!!.mutate()
                as android.graphics.drawable.GradientDrawable
            val strokeWidth = (resources.displayMetrics.density).toInt().coerceAtLeast(1)
            if (tint != null) {
                // Same look as the website's .svc-badge-*: tint colour at 15 % fill, 30 % border.
                val c = android.graphics.Color.parseColor(tint)
                bg.setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(c, 38))
                bg.setStroke(strokeWidth, androidx.core.graphics.ColorUtils.setAlphaComponent(c, 77))
            } else {
                bg.setStroke(strokeWidth, android.graphics.Color.parseColor(color))
            }
            tv.background = bg
            if (onClick != null) {
                tv.setOnClickListener { onClick() }
                tv.foreground = androidx.core.content.ContextCompat.getDrawable(this,
                    android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
            }
            group.addView(tv)
        }
        if (service.shuttingDown) badge(getString(R.string.badge_shutting_down), "#FF6B6B")
        if (service.isNew) badge(getString(R.string.badge_new), "#8BC34A")
        // Website colours (extra.css .svc-badge-ha / .svc-badge-sso, dark theme)
        if (service.highlyAvailable) badge("⚡ " + getString(R.string.badge_high_availability), "#E9A23B", tint = "#F2BD57")
        if (service.needsAccount) badge("🔐 " + getString(R.string.badge_account), "#9590E3", tint = "#6B67D4")
        if (service.recommended) badge(getString(R.string.badge_recommended), "#90A4AE")
        if (ServiceActions.isDns(service)) badge("⚙ " + getString(R.string.dns_setup), "#81D4FA", onClick = { ServiceActions.showDnsSetup(this) })
        ServiceActions.addressesFor(service)?.let { addr ->
            badge("⧉ " + getString(R.string.copy_addresses), "#81D4FA", onClick = { ServiceActions.copy(this, service.name, addr) })
        }
        group.visibility = if (group.childCount > 0) android.view.View.VISIBLE else android.view.View.GONE
    }
}
