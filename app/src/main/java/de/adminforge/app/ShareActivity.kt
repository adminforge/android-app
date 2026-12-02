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
import android.widget.Toast
import androidx.core.content.IntentCompat
import kotlin.concurrent.thread

/**
 * Share target ("Share with adminForge"): shared text or files are handed to a matching adminForge
 * service. Text goes to the clipboard (the web services can't be pre-filled via URL), files are
 * passed to WebActivity, which answers the service's first file picker with them.
 */
class ShareActivity : BaseActivity() {

    // Candidate services per content type, by catalog link. Only those still in the catalog are
    // offered, with the catalog's current name.
    private val textTargets = listOf(
        "https://notebin.de",
        "https://translate.adminforge.de",
        "https://pwpush.adminforge.de",
        "https://share.adminforge.de",
        "https://qr.adminforge.de"
    )
    private val fileTargets = listOf(
        "https://share.adminforge.de",
        "https://send.adminforge.de",
        "https://upload.adminforge.de",
        "https://nowtransfer.de",
        "https://img.adminforge.de",
        "https://pdf.adminforge.de"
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

    private fun showTargets(text: String?, uris: List<Uri>, types: List<String>) {
        val catalog = ServiceCatalog.load(this).flatMap { it.services }
            .associateBy { it.link.trimEnd('/') }
        val candidates = if (uris.isNotEmpty()) fileTargets.filter { link ->
            when (link) {
                // image and PDF tools only make sense if everything shared is of that kind
                "https://img.adminforge.de" -> types.all { it.startsWith("image/") }
                "https://pdf.adminforge.de" -> types.all { it == "application/pdf" }
                else -> true
            }
        } else textTargets
        val targets = candidates.mapNotNull { catalog[it] }
        if (targets.isEmpty()) {
            finish()
            return
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(if (uris.isNotEmpty()) R.string.share_files_title else R.string.share_text_title)
            .setItems(targets.map { it.name + "\n" + it.description }.toTypedArray()) { _, which ->
                val target = targets[which]
                if (uris.isNotEmpty()) openWithFiles(target, ArrayList(uris)) else openWithText(target, text!!)
            }
            .setOnDismissListener { finish() }
            .show()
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

    private fun webIntent(target: Service) = Intent(this, WebActivity::class.java)
        .putExtra("URL", target.link)
        .putExtra("FROM_HOME_SERVICE", true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun openWithText(target: Service, text: String) {
        // Shared text may be a password (Password Pusher, Pastebin): mark the clip as sensitive so
        // Android 13+ hides it in the clipboard preview and keyboard suggestions.
        val clip = ClipData.newPlainText(target.name, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(this, R.string.share_text_copied, Toast.LENGTH_SHORT).show()
        startActivity(webIntent(target))
    }

    private fun openWithFiles(target: Service, uris: ArrayList<Uri>) {
        val intent = webIntent(target).putParcelableArrayListExtra(WebActivity.EXTRA_SHARED_URIS, uris)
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

    companion object {
        private const val MAX_FILES = 50
    }
}
