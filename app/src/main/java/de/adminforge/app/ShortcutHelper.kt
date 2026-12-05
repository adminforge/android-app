package de.adminforge.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.util.concurrent.Executors

/**
 * Launcher shortcuts: pinned favorites appear when long-pressing the app icon, and any service can
 * be put on the home screen. Shortcuts open MainActivity with [EXTRA_OPEN_URL]; MainActivity only
 * follows links that are in the catalog, since it is exported and anyone could send that extra.
 */
object ShortcutHelper {
    const val EXTRA_OPEN_URL = "OPEN_URL"
    private const val MAX_DYNAMIC = 4
    // One worker: favorites updates run in order, so a slow icon download can't let an older
    // favorites list overwrite a newer one.
    private val worker = Executors.newSingleThreadExecutor()

    fun canPinToHomeScreen(context: Context) = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    // Last favorites list; the dynamic shortcuts are favorites + recent share targets together,
    // so publishing one never drops the other. Only touched on [worker].
    @Volatile private var lastFavorites: List<Service>? = null

    /** Republishes the favorites as dynamic shortcuts (icons may need downloading, so off-thread). */
    fun updateFavorites(context: Context, favorites: List<Service>) {
        lastFavorites = favorites
        publish(context.applicationContext)
    }

    // --- Direct Share: recently used share targets in Android's share sheet ---

    private const val SHARE_PREFIX = "share:"
    private const val KEY_SHARE_RECENT = "share_recent"
    private const val MAX_SHARE = 3
    private const val CATEGORY_SHARE_TEXT = "de.adminforge.app.SHARE_TEXT"
    private const val CATEGORY_SHARE_FILE = "de.adminforge.app.SHARE_FILE"

    fun shareShortcutId(link: String) = SHARE_PREFIX + link.trimEnd('/')

    /** Share target links, most recently used first. */
    fun recentShareLinks(context: Context): List<String> =
        context.getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)
            .getString(KEY_SHARE_RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }

    fun reportShareUsed(context: Context, link: String) {
        val appContext = context.applicationContext
        val list = (listOf(link) + recentShareLinks(appContext).filter { it != link }).take(5)
        appContext.getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE).edit()
            .putString(KEY_SHARE_RECENT, list.joinToString("\n")).apply()
        publish(appContext)
    }

    private fun publish(appContext: Context) {
        worker.execute {
            try {
                val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(appContext)
                val catalog = ServiceCatalog.load(appContext).flatMap { it.services }.associateBy { it.link.trimEnd('/') }
                // Shared without the app having been opened: take the pinned services from prefs.
                val pinned = appContext.getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)
                    .getStringSet("pinned_services", emptySet()).orEmpty().map { it.trimEnd('/') }.toSet()
                val favorites = (lastFavorites ?: catalog.values.filter { it.link.trimEnd('/') in pinned })
                    .take(minOf(MAX_DYNAMIC, max)).mapIndexed { i, s -> build(appContext, s, rank = i) }
                // Ranks after the favorites, so the launcher's long-press menu still shows those first.
                val shares = recentShareLinks(appContext).mapNotNull { catalog[it] }
                    .take(maxOf(0, minOf(MAX_SHARE, max - favorites.size)))
                    .mapIndexed { i, s -> buildShare(appContext, s, rank = 10 + i) }
                ShortcutManagerCompat.setDynamicShortcuts(appContext, favorites + shares)
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    private fun buildShare(context: Context, service: Service, rank: Int): ShortcutInfoCompat {
        val link = service.link.trimEnd('/')
        val categories = mutableSetOf<String>()
        if (ShareActivity.acceptsText(link)) categories.add(CATEGORY_SHARE_TEXT)
        if (ShareActivity.acceptsFiles(link)) categories.add(CATEGORY_SHARE_FILE)
        // Not long-lived: that is meant for conversations and forbids bitmap icons (the service logos).
        return builder(context, service, shareShortcutId(link), rank)
            .setCategories(categories)
            .build()
    }

    fun pinToHomeScreen(context: Context, service: Service) {
        val appContext = context.applicationContext
        worker.execute {
            try {
                ShortcutManagerCompat.requestPinShortcut(appContext, build(appContext, service, rank = 0), null)
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
    }

    private fun build(context: Context, service: Service, rank: Int): ShortcutInfoCompat =
        builder(context, service, "svc:" + service.link.trimEnd('/'), rank).build()

    private fun builder(context: Context, service: Service, id: String, rank: Int): ShortcutInfoCompat.Builder {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(EXTRA_OPEN_URL, service.link)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val icon = IconCache.get(context, service.iconUrl)?.let { IconCompat.createWithAdaptiveBitmap(adaptive(it)) }
            ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher)
        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(shortLabel(service.name))
            .setLongLabel(service.name)
            .setIcon(icon)
            .setIntent(intent)
            .setRank(rank)
    }

    // Launchers truncate long labels anyway; never cut inside a surrogate pair (emoji).
    private fun shortLabel(name: String): String {
        if (name.length <= 25) return name
        var end = 25
        if (Character.isHighSurrogate(name[end - 1])) end--
        return name.substring(0, end).trimEnd()
    }

    // Service logos are arbitrary shapes made for the dark cards: place them inside the adaptive
    // icon safe zone (inner 66 of 108 units) on the card colour, so launchers can mask freely.
    private fun adaptive(logo: Bitmap): Bitmap {
        val size = 216
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.parseColor("#262626"))
        val box = (size * 0.5f).toInt()
        val scale = minOf(box.toFloat() / logo.width, box.toFloat() / logo.height)
        val w = (logo.width * scale).toInt()
        val h = (logo.height * scale).toInt()
        val left = (size - w) / 2
        val top = (size - h) / 2
        canvas.drawBitmap(logo, null, Rect(left, top, left + w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
