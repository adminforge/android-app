package de.adminforge.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.util.Patterns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import kotlin.concurrent.thread

/**
 * Share target ("Share with adminForge"). The dialog only lists services that fit what is shared
 * (link, text, image, PDF, other files), grouped by what they do, with the recently used ones on
 * top. Links/text go to a service's own share URL where it has one (Mastodon, linkding, Wallabag),
 * otherwise WebActivity types them into the page; files answer the page's first file picker.
 * Recently used targets are also published as Direct Share shortcuts (see [ShortcutHelper]).
 */
class ShareActivity : BaseActivity() {

    enum class Kind { LINK, TEXT, IMAGE, PDF, FILE }

    enum class Section(val title: Int) {
        POST(R.string.share_section_post),
        SAVE(R.string.share_section_save),
        SEND(R.string.share_section_send),
        TOOLS(R.string.share_section_tools)
    }

    /** A catalog service that accepts shared content; [prefill] builds its share URL. */
    class Target(
        val link: String,
        val kinds: Set<Kind>,
        val section: Section,
        val action: Int,
        val prefill: ((String) -> String)? = null,
        /** No field the app can fill: the content only goes to the clipboard. */
        val clipboardOnly: Boolean = false
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        val candidates = candidateUris()
        if (candidates.isEmpty()) {
            if (text == null) finish() else showTargets(text, emptyList(), emptyList())
            return
        }

        // Opening a foreign provider's stream may block for as long as that provider wants, so the
        // readability check and MIME lookup run off the main thread (no ANR from a hostile app).
        thread {
            val readable = candidates.filter { canRead(it) }
            val types = readable.map { uri ->
                try { contentResolver.getType(uri) } catch (e: Exception) { null } ?: intent.type ?: ""
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    readable.isNotEmpty() -> showTargets(null, readable, types)
                    text != null -> showTargets(text, emptyList(), emptyList())
                    else -> {
                        Toast.makeText(this, R.string.share_files_no_access, Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
            }
        }
    }

    private fun kindOf(text: String?, types: List<String>): Kind = when {
        types.isNotEmpty() && types.all { it.startsWith("image/") } -> Kind.IMAGE
        types.isNotEmpty() && types.all { it == "application/pdf" } -> Kind.PDF
        types.isNotEmpty() -> Kind.FILE
        text != null && linkIn(text) != null -> Kind.LINK
        else -> Kind.TEXT
    }

    private fun showTargets(text: String?, uris: List<Uri>, types: List<String>) {
        val kind = kindOf(text, types)
        val catalog = ServiceCatalog.load(this).flatMap { it.services }.associateBy { it.link.trimEnd('/') }
        // Only services still in the catalog are offered, with the catalog's current name and icon.
        val offered = TARGETS.filter { kind in it.kinds }
            .mapNotNull { t -> catalog[t.link]?.let { t to it } }
        if (offered.isEmpty()) {
            finish()
            return
        }

        // Direct Share: the user already picked the service in Android's share sheet.
        val shortcutId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
        offered.firstOrNull { ShortcutHelper.shareShortcutId(it.first.link) == shortcutId }?.let {
            open(it.first, it.second, kind, text, uris)
            finish()
            return
        }

        val pinned = getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)
            .getStringSet("pinned_services", emptySet()).orEmpty().map { it.trimEnd('/') }.toSet()
        val recentLinks = ShortcutHelper.recentShareLinks(this)
        val recent = recentLinks.mapNotNull { l -> offered.firstOrNull { it.first.link == l } }.take(MAX_RECENT)
        val rows = mutableListOf<Any>()
        if (recent.isNotEmpty()) {
            rows.add(getString(R.string.share_section_recent))
            rows.addAll(recent)
        }
        for (section in Section.values()) {
            val items = offered.filter { it.first.section == section && it !in recent }
                .sortedBy { if (it.first.link in pinned) 0 else 1 }
            if (items.isEmpty()) continue
            rows.add(getString(section.title))
            rows.addAll(items)
        }

        val builder = androidx.appcompat.app.AlertDialog.Builder(this)
        val adapter = TargetAdapter(builder.context, rows)
        builder
            .setTitle(when (kind) {
                Kind.LINK -> R.string.share_link_title
                Kind.TEXT -> R.string.share_text_title
                else -> R.string.share_files_title
            })
            .setAdapter(adapter) { _, which ->
                @Suppress("UNCHECKED_CAST")
                val row = rows[which] as? Pair<Target, Service> ?: return@setAdapter
                open(row.first, row.second, kind, text, uris)
            }
            .setOnDismissListener { finish() }
            .show()
    }

    private fun open(target: Target, service: Service, kind: Kind, text: String?, uris: List<Uri>) {
        ShortcutHelper.reportShareUsed(this, target.link)
        when {
            uris.isNotEmpty() -> openWithFiles(service, ArrayList(uris))
            text == null -> return
            else -> {
                // Link-only services get just the URL, not the page title some browsers add.
                val content = if (kind == Kind.LINK && target.link != MASTODON) linkIn(text) ?: text else text
                val prefill = target.prefill
                if (prefill != null) openUrl(prefill(content))
                else openWithText(service, content, fill = !target.clipboardOnly)
            }
        }
    }

    /** The first http(s) URL in a short share ("Title https://…" from browsers), else null. */
    private fun linkIn(text: String): String? {
        val m = Patterns.WEB_URL.matcher(text)
        if (!m.find()) return null
        val url = m.group()
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        return if (text.length - url.length <= 200) url else null
    }

    private inner class TargetAdapter(private val ctx: Context, private val rows: List<Any>) : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position] is String) 0 else 1
        override fun isEnabled(position: Int) = rows[position] !is String
        override fun areAllItemsEnabled() = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val inflater = LayoutInflater.from(ctx)
            val row = rows[position]
            if (row is String) {
                val v = (convertView ?: inflater.inflate(R.layout.item_share_header, parent, false)) as TextView
                v.text = row
                return v
            }
            @Suppress("UNCHECKED_CAST")
            val pair = row as Pair<Target, Service>
            val target = pair.first
            val service = pair.second
            val v = convertView ?: inflater.inflate(R.layout.item_share_target, parent, false)
            v.findViewById<TextView>(R.id.share_name).text =
                if (service.needsAccount) service.name + " 🔐" else service.name
            v.findViewById<TextView>(R.id.share_action).setText(target.action)
            val icon = v.findViewById<ImageView>(R.id.share_icon)
            icon.setImageDrawable(null)
            icon.tag = service.iconUrl
            IconCache.load(ctx, service.iconUrl) { bmp -> if (icon.tag == service.iconUrl) icon.setImageBitmap(bmp) }
            return v
        }
    }

    private fun webIntent(url: String) = Intent(this, WebActivity::class.java)
        .putExtra("URL", url)
        .putExtra("FROM_HOME_SERVICE", true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun copy(label: String, text: String) {
        // Shared text may be a password (Password Pusher, Pastebin): mark the clip as sensitive so
        // Android 13+ hides it in the clipboard preview and keyboard suggestions.
        val clip = ClipData.newPlainText(label, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    }

    /** Service with its own share URL: the content travels in the URL, no clipboard needed. */
    private fun openUrl(url: String) {
        startActivity(webIntent(url))
    }

    private fun openWithText(target: Service, text: String, fill: Boolean) {
        // The clipboard stays as a fallback for pages without a text field the app can fill.
        copy(target.name, text)
        Toast.makeText(this, if (fill) R.string.share_text_copied else R.string.share_text_paste, Toast.LENGTH_SHORT).show()
        val intent = webIntent(target.link)
        if (fill) intent.putExtra(WebActivity.EXTRA_SHARED_TEXT, text.take(MAX_TEXT))
        startActivity(intent)
    }

    private fun openWithFiles(target: Service, uris: ArrayList<Uri>) {
        val intent = webIntent(target.link).putParcelableArrayListExtra(WebActivity.EXTRA_SHARED_URIS, uris)
        // Pass on the read grant we received for the shared files.
        val clip = ClipData.newRawUri(null, uris[0])
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        intent.clipData = clip
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
            Toast.makeText(this, R.string.share_files_hint, Toast.LENGTH_LONG).show()
        } catch (e: SecurityException) {
            Toast.makeText(this, R.string.share_files_no_access, Toast.LENGTH_LONG).show()
        }
    }

    /** content:// URIs from the intent that are not served by this app itself. */
    private fun candidateUris(): List<Uri> {
        val all = try {
            when (intent.action) {
                Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let { listOf(it) } ?: emptyList()
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
                else -> emptyList()
            }
        } catch (e: Exception) {
            emptyList() // malformed extras from the sender
        }
        return all.filter { uri -> uri.scheme == "content" && !isOwnProvider(uri) }.take(MAX_FILES)
    }

    // Never upload our own files: another app could otherwise make us read our private FileProvider
    // ("confused deputy"). The authority is resolved the way the system does it, so tricks like a
    // "0@" user prefix (content://0@<our authority>/...) can't slip past a plain string compare.
    private fun isOwnProvider(uri: Uri): Boolean {
        val authority = uri.authority ?: return true
        if (authority.contains('@')) return true
        if (authority.startsWith(packageName)) return true
        // Unresolvable (package visibility on Android 11+) is not "ours"; canRead() still decides.
        val owner = try {
            packageManager.resolveContentProvider(authority, 0)?.packageName
        } catch (e: Exception) {
            null
        }
        return owner == packageName
    }

    private fun canRead(uri: Uri): Boolean = try {
        contentResolver.openInputStream(uri)?.close()
        true
    } catch (e: Exception) {
        false
    }

    companion object {
        private const val MAX_FILES = 50
        // Keeps the intent well below Android's transaction size limit.
        private const val MAX_TEXT = 100_000
        private const val MAX_RECENT = 2
        private const val MASTODON = "https://kanoa.de"

        private fun enc(s: String) = Uri.encode(s)
        private val LINK_TEXT = setOf(Kind.LINK, Kind.TEXT)
        private val ALL_FILES = setOf(Kind.IMAGE, Kind.PDF, Kind.FILE)

        /** Every catalog service that can take shared content, by catalog link. */
        val TARGETS = listOf(
            // Post
            Target(MASTODON, LINK_TEXT, Section.POST, R.string.share_act_post, { "$MASTODON/share?text=" + enc(it) }),
            Target("https://pixelshot.it", setOf(Kind.IMAGE), Section.POST, R.string.share_act_photo_post),
            // Save & read
            Target("https://bag.adminforge.de", setOf(Kind.LINK), Section.SAVE, R.string.share_act_read_later,
                { "https://bag.adminforge.de/bookmarklet?url=" + enc(it) }),
            Target("https://linkding.adminforge.de", setOf(Kind.LINK), Section.SAVE, R.string.share_act_bookmark,
                { "https://linkding.adminforge.de/bookmarks/new?url=" + enc(it) }),
            Target("https://links.adminforge.de", setOf(Kind.LINK), Section.SAVE, R.string.share_act_bookmark_paste,
                clipboardOnly = true),
            Target("https://my.adminforge.de", ALL_FILES, Section.SAVE, R.string.share_act_cloud),
            // Send
            Target("https://notebin.de", LINK_TEXT, Section.SEND, R.string.share_act_encrypted),
            Target("https://pwpush.adminforge.de", LINK_TEXT, Section.SEND, R.string.share_act_expiring),
            Target("https://pw.adminforge.de", setOf(Kind.TEXT), Section.SEND, R.string.share_act_password),
            Target("https://share.adminforge.de", setOf(Kind.TEXT) + ALL_FILES, Section.SEND, R.string.share_act_e2e),
            Target("https://send.adminforge.de", ALL_FILES, Section.SEND, R.string.share_act_send_encrypted),
            Target("https://upload.adminforge.de", ALL_FILES, Section.SEND, R.string.share_act_upload_link),
            Target("https://nowtransfer.de", ALL_FILES, Section.SEND, R.string.share_act_quick_transfer),
            Target("https://dropfile.at", ALL_FILES, Section.SEND, R.string.share_act_local_device),
            Target("https://img.adminforge.de", setOf(Kind.IMAGE), Section.SEND, R.string.share_act_image_upload),
            Target("https://sign.adminforge.de", setOf(Kind.PDF), Section.SEND, R.string.share_act_sign),
            // Tools
            Target("https://tny.lv", setOf(Kind.LINK), Section.TOOLS, R.string.share_act_shorten),
            Target("https://translate.adminforge.de", setOf(Kind.TEXT), Section.TOOLS, R.string.share_act_translate),
            Target("https://mozhi.adminforge.de", setOf(Kind.TEXT), Section.TOOLS, R.string.share_act_translate_multi),
            Target("https://qr.adminforge.de", LINK_TEXT, Section.TOOLS, R.string.share_act_qr),
            Target("https://pdf.adminforge.de", setOf(Kind.PDF), Section.TOOLS, R.string.share_act_pdf_tools),
            Target("https://hat.adminforge.de", ALL_FILES, Section.TOOLS, R.string.share_act_encrypt_file)
        )

        /** Whether a target takes text/links (Direct Share category) or files. */
        fun acceptsText(link: String) = TARGETS.any { it.link == link && it.kinds.any { k -> k in LINK_TEXT } }
        fun acceptsFiles(link: String) = TARGETS.any { it.link == link && it.kinds.any { k -> k in ALL_FILES } }
    }
}
