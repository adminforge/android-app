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

    /** Republishes the favorites as dynamic shortcuts (icons may need downloading, so off-thread). */
    fun updateFavorites(context: Context, favorites: List<Service>) {
        val appContext = context.applicationContext
        worker.execute {
            try {
                val max = minOf(MAX_DYNAMIC, ShortcutManagerCompat.getMaxShortcutCountPerActivity(appContext))
                val shortcuts = favorites.take(max).mapIndexed { i, s -> build(appContext, s, rank = i) }
                ShortcutManagerCompat.setDynamicShortcuts(appContext, shortcuts)
            } catch (e: Throwable) {
                e.printStackTrace()
            }
        }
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

    private fun build(context: Context, service: Service, rank: Int): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .putExtra(EXTRA_OPEN_URL, service.link)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val icon = IconCache.get(context, service.iconUrl)?.let { IconCompat.createWithAdaptiveBitmap(adaptive(it)) }
            ?: IconCompat.createWithResource(context, R.mipmap.ic_launcher)
        return ShortcutInfoCompat.Builder(context, "svc:" + service.link.trimEnd('/'))
            .setShortLabel(shortLabel(service.name))
            .setLongLabel(service.name)
            .setIcon(icon)
            .setIntent(intent)
            .setRank(rank)
            .build()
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
