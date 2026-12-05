package de.adminforge.app

import android.Manifest
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.snackbar.Snackbar
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Downloads from the in-app browser.
 *
 * - http(s): Android's DownloadManager with the WebView's cookies and User-Agent, so downloads
 *   behind a login (Nextcloud, ...) work. Handing them to the external browser lost the session.
 * - blob:/data: (client-side encrypting services: Send/SkySend, hat.sh, CryptPad, Ente, the QR
 *   generator): the bytes only exist inside the page. A script injected at document start into
 *   adminForge/catalog frames catches `<a download>` clicks on blob:/data: links, reads the blob
 *   (kept from URL.createObjectURL, so an immediate revokeObjectURL doesn't lose it) and streams
 *   it in base64 chunks to [Bridge]. Other blob downloads reach the DownloadListener and are
 *   fetched in the main frame as a fallback. Files land in the public Download folder.
 *
 * The bridge only accepts calls carrying a per-screen random token (only injected into trusted
 * frames) while the top-level page is an https adminForge or catalog service page.
 */
class WebDownloads(
    private val activity: WebActivity,
    private val webView: WebView,
    private val isTrusted: (Uri?) -> Boolean,
    private val trustedHosts: Set<String>,
    private val withPermissions: (List<String>, () -> Unit) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    /** Top-level page URL, updated on the main thread; read by the bridge thread. */
    @Volatile
    var currentPageUrl: String? = null

    private class Pending(val file: File, val out: FileOutputStream, val name: String, val mime: String) {
        var written = 0L
    }

    private val pending = HashMap<Int, Pending>()
    private var nextId = 1

    fun install() {
        webView.addJavascriptInterface(Bridge(), BRIDGE_NAME)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val rules = mutableSetOf("https://adminforge.de", "https://*.adminforge.de")
            trustedHosts.filter { HOST_RE.matches(it) }.forEach { rules += "https://$it" }
            try {
                WebViewCompat.addDocumentStartJavaScript(webView, script(), rules)
            } catch (e: Exception) {
                // Invalid rule or WebView quirk: the DownloadListener fallback still works.
            }
        }
        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            onDownload(url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun script() = HOOK_JS.replace("__TOKEN__", token).replace("__MAX__", MAX_BYTES.toString())

    private fun onDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        when {
            url.startsWith("https://", true) || url.startsWith("http://", true) ->
                withLinkName(url, contentDisposition) { hint -> enqueueHttp(url, userAgent, contentDisposition, mimeType, hint) }
            url.startsWith("blob:", true) -> {
                // Bytes have to come out of the page; only trusted pages get the bridge script.
                if (!isTrusted(webView.url?.let(Uri::parse))) {
                    toast(activity.getString(R.string.download_save_failed))
                    return
                }
                val name = contentDispositionName(contentDisposition)
                val call = "window.__afdl.fromUrl(${q(url)},${q(mimeType ?: "")},${q(name ?: "")});"
                // Without document-start script support the helper is installed on demand.
                webView.evaluateJavascript("if(!window.__afdl){${script()}}$call", null)
            }
            url.startsWith("data:", true) -> saveDataUrl(url, mimeType, contentDisposition)
        }
    }

    private fun q(s: String) = org.json.JSONObject.quote(s)

    private fun contentDispositionName(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        // RFC 6266: the encoded filename* wins over the plain filename.
        Regex("filename\\*\\s*=\\s*UTF-8''([^;\\s]+)", RegexOption.IGNORE_CASE).find(cd)?.groupValues?.get(1)
            ?.let { runCatching { Uri.decode(it) }.getOrNull() }?.takeIf { it.isNotBlank() }?.let { return it }
        return Regex("filename\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))", RegexOption.IGNORE_CASE).find(cd)
            ?.groupValues?.let { it[1].ifEmpty { it[2] } }?.takeIf { it.isNotBlank() }
    }

    // --- http(s) ---------------------------------------------------------------------------

    /**
     * The WebView doesn't pass the `download="name"` of the clicked link. Without a file name in
     * Content-Disposition (which wins, as in browsers), ask the page script which name the link
     * had; otherwise the name is guessed from the URL (e.g. "00d1...++uuid.bin").
     */
    private fun withLinkName(url: String, contentDisposition: String?, then: (String?) -> Unit) {
        if (contentDispositionName(contentDisposition) != null || !isTrusted(webView.url?.let(Uri::parse))) {
            then(null)
            return
        }
        webView.evaluateJavascript("window.__afdl?window.__afdl.nameFor(${q(url)}):null") { result ->
            val name = runCatching { org.json.JSONTokener(result ?: "null").nextValue() as? String }.getOrNull()
            then(name?.takeIf { it.isNotBlank() })
        }
    }

    private fun enqueueHttp(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?, linkName: String?) {
        // URLUtil.guessFileName misses `filename="a.png"` when another parameter follows it (as in
        // `attachment; filename="a.png"; filename*=UTF-8''a.png`) and falls back to the URL.
        val name = sanitizeFileName(
            contentDispositionName(contentDisposition) ?: linkName
                ?: URLUtil.guessFileName(url, contentDisposition, mimeType),
            mimeType
        )
        val start = {
            try {
                val request = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                cleanMime(mimeType)?.let { request.setMimeType(it) }
                CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
                if (!userAgent.isNullOrBlank()) request.addRequestHeader("User-Agent", userAgent)
                webView.url?.takeIf { it.startsWith("https://") }?.let { request.addRequestHeader("Referer", it) }
                val dm = activity.getSystemService(DownloadManager::class.java)
                dm.enqueue(request)
                toast(activity.getString(R.string.download_started, name))
            } catch (e: Exception) {
                toast(activity.getString(R.string.download_save_failed))
            }
        }
        withStoragePermission(start) { toast(activity.getString(R.string.download_permission_denied)) }
    }

    // --- data: (native) --------------------------------------------------------------------

    private fun saveDataUrl(url: String, mimeType: String?, contentDisposition: String?) {
        if (url.length > MAX_BYTES / 3 * 4 + 1024) {
            toast(activity.getString(R.string.download_too_large, MAX_BYTES / (1024 * 1024)))
            return
        }
        IO.execute {
            val comma = url.indexOf(',')
            val bytes: ByteArray? = try {
                if (comma < 0) null else {
                    val meta = url.substring(5, comma)
                    val payload = url.substring(comma + 1)
                    if (meta.endsWith(";base64", true)) Base64.decode(payload, Base64.DEFAULT)
                    else Uri.decode(payload).toByteArray()
                }
            } catch (e: Exception) { null }
            val mime = cleanMime(mimeType) ?: cleanMime(url.substring(5, maxOf(5, comma)).substringBefore(';'))
                ?: "application/octet-stream"
            if (bytes == null) {
                main.post { toast(activity.getString(R.string.download_save_failed)) }
                return@execute
            }
            val tmp = tempFile()
            try {
                tmp.writeBytes(bytes)
            } catch (e: Exception) {
                tmp.delete()
                main.post { toast(activity.getString(R.string.download_save_failed)) }
                return@execute
            }
            main.post { publish(tmp, sanitizeFileName(contentDispositionName(contentDisposition), mime), mime) }
        }
    }

    // --- JS bridge (blob:/data: from the page) ---------------------------------------------

    private fun allowed(t: String?): Boolean =
        t == token && isTrusted(currentPageUrl?.let { runCatching { Uri.parse(it) }.getOrNull() })

    /** Called on the WebView's JavaBridge thread. Only these three methods are exposed. */
    private inner class Bridge {
        /** Starts a file; returns its id, or -1 if refused (too large, untrusted, I/O error). */
        @JavascriptInterface
        fun begin(t: String?, name: String?, mime: String?, size: Double): Int {
            if (!allowed(t)) return -1
            if (size.isNaN() || size < 0 || size > MAX_BYTES) {
                main.post { toast(activity.getString(R.string.download_too_large, MAX_BYTES / (1024 * 1024))) }
                return -1
            }
            val cleanMime = cleanMime(mime) ?: "application/octet-stream"
            return try {
                val file = tempFile()
                synchronized(pending) {
                    if (pending.size >= 4) return -1
                    val id = nextId++
                    pending[id] = Pending(file, FileOutputStream(file), sanitizeFileName(name, cleanMime), cleanMime)
                    id
                }
            } catch (e: Exception) {
                -1
            }
        }

        /** Appends a base64 chunk; false aborts the transfer. */
        @JavascriptInterface
        fun chunk(t: String?, id: Int, data: String?): Boolean {
            if (!allowed(t) || data == null) return false
            val p = synchronized(pending) { pending[id] } ?: return false
            return try {
                val bytes = Base64.decode(data, Base64.DEFAULT)
                p.written += bytes.size
                if (p.written > MAX_BYTES) throw IllegalStateException("too large")
                p.out.write(bytes)
                true
            } catch (e: Exception) {
                abort(id)
                false
            }
        }

        /** Finishes ([ok]) or aborts a transfer; id -1 reports a failure before [begin]. */
        @JavascriptInterface
        fun end(t: String?, id: Int, ok: Boolean) {
            if (t != token) return
            val p = synchronized(pending) { pending.remove(id) }
            if (p == null) {
                if (!ok) main.post { toast(activity.getString(R.string.download_save_failed)) }
                return
            }
            runCatching { p.out.close() }
            if (!ok || !allowed(t)) {
                p.file.delete()
                main.post { toast(activity.getString(R.string.download_save_failed)) }
                return
            }
            main.post { publish(p.file, p.name, p.mime) }
        }
    }

    private fun abort(id: Int) {
        val p = synchronized(pending) { pending.remove(id) } ?: return
        runCatching { p.out.close() }
        p.file.delete()
        main.post { toast(activity.getString(R.string.download_save_failed)) }
    }

    /** Drops unfinished transfers when the screen goes away. */
    fun release() {
        val all = synchronized(pending) { pending.values.toList().also { pending.clear() } }
        all.forEach { runCatching { it.out.close() }; it.file.delete() }
    }

    // --- Storing in Download/ --------------------------------------------------------------

    private fun tempFile(): File {
        val dir = File(activity.cacheDir, "web_downloads").apply { mkdirs() }
        return File.createTempFile("download", ".part", dir)
    }

    /** Main thread: moves [tmp] into the public Download folder and offers to open it. */
    private fun publish(tmp: File, name: String, rawMime: String) {
        // Type from the extension, so MediaStore keeps the name and "Open" finds a matching app.
        val mime = mimeFor(name, rawMime)
        withStoragePermission({
            IO.execute {
                val saved = try {
                    if (Build.VERSION.SDK_INT >= 29) storeMediaStore(tmp, name, mime) else storeLegacy(tmp, name, mime)
                } catch (e: Exception) {
                    null
                } finally {
                    tmp.delete()
                }
                main.post {
                    if (saved == null) toast(activity.getString(R.string.download_save_failed))
                    else showSaved(saved.second, saved.first, mime)
                }
            }
        }) {
            tmp.delete()
            toast(activity.getString(R.string.download_permission_denied))
        }
    }

    /** Returns the content uri and the name the file actually got (duplicates are renamed). */
    private fun storeMediaStore(tmp: File, name: String, mime: String): Pair<Uri, String>? {
        val resolver = activity.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                ?: throw IllegalStateException("no stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val finalName = runCatching {
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            return uri to (finalName ?: name)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun storeLegacy(tmp: File, name: String, mime: String): Pair<Uri, String>? {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        dir.mkdirs()
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var target = File(dir, name)
        var n = 1
        while (target.exists()) target = File(dir, "$base ($n)$ext").also { n++ }
        tmp.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it) } }
        // The media scanner hands back a content:// uri other apps may open.
        val lock = Object()
        var scanned: Uri? = null
        var done = false
        MediaScannerConnection.scanFile(activity.applicationContext, arrayOf(target.absolutePath), arrayOf(mime)) { _, uri ->
            synchronized(lock) { scanned = uri; done = true; lock.notifyAll() }
        }
        synchronized(lock) { if (!done) lock.wait(5000) }
        return (scanned ?: Uri.EMPTY) to target.name
    }

    private fun withStoragePermission(then: () -> Unit, denied: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            then()
            return
        }
        val perm = Manifest.permission.WRITE_EXTERNAL_STORAGE
        withPermissions(listOf(perm)) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(activity, perm) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED) then() else denied()
        }
    }

    private fun showSaved(name: String, uri: Uri, mime: String) {
        val text = activity.getString(R.string.download_saved, name)
        if (activity.isFinishing || activity.isDestroyed) {
            Toast.makeText(activity.applicationContext, text, Toast.LENGTH_LONG).show()
            return
        }
        val bar = Snackbar.make(webView, text, Snackbar.LENGTH_LONG)
        if (uri != Uri.EMPTY) {
            bar.setAction(R.string.download_open) {
                try {
                    activity.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (e: ActivityNotFoundException) {
                    toast(activity.getString(R.string.no_app_found))
                }
            }
        }
        activity.findViewById<android.view.View>(R.id.bottom_bar_container)?.let { bar.anchorView = it }
        bar.show()
    }

    private fun toast(text: String) {
        Toast.makeText(activity.applicationContext, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        const val MAX_BYTES = 100L * 1024 * 1024
        private const val BRIDGE_NAME = "AdminForgeDownloads"
        private val HOST_RE = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+")
        private val MIME_RE = Regex("[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,63}/[a-zA-Z0-9][a-zA-Z0-9!#$&^_.+-]{0,127}")

        /** Saving outlives the screen; one file at a time is plenty. */
        private val IO = Executors.newSingleThreadExecutor()

        /**
         * The type matching the file extension when Android knows it, else [mime]. MediaStore
         * appends an extension when name and type disagree ("notes.md" as text/plain became
         * "notes.md.txt") and mangles duplicates of generic types ("a.png (1)").
         */
        fun mimeFor(name: String, mime: String?): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            val byExt = if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            return byExt ?: cleanMime(mime) ?: "application/octet-stream"
        }

        fun cleanMime(mime: String?): String? =
            mime?.substringBefore(';')?.trim()?.lowercase()?.takeIf { MIME_RE.matches(it) }

        /** Plain file name: no path parts, control or reserved characters, sane length, extension. */
        fun sanitizeFileName(raw: String?, mime: String?): String {
            var name = (raw ?: "").substringAfterLast('/').substringAfterLast('\\')
            name = name.replace(Regex("[\\u0000-\\u001f\\u007f:*?\"<>|]"), "_").trim().trimStart('.').trim()
            if (name.isBlank()) name = "download"
            if (!name.contains('.')) {
                val ext = cleanMime(mime)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                if (ext != null) name = "$name.$ext"
            }
            if (name.length > 120) {
                val ext = name.substringAfterLast('.', "").take(16)
                name = name.take(120 - ext.length - 1).trimEnd() + if (ext.isEmpty()) "" else ".$ext"
            }
            return name
        }

        // Injected at document start into trusted frames (or on demand into the main frame).
        // Keeps blobs from URL.createObjectURL (revocation is delayed by a minute so a download
        // started right before revokeObjectURL still finds them), intercepts <a download> clicks
        // on blob:/data: links (user taps, a.click(), dispatchEvent(click)) and streams the bytes
        // to the bridge in base64 chunks.
        // Service-worker downloads (Send, SkySend: a script clicks a same-origin link that a
        // service worker answers with a decrypted stream) can't go through the DownloadListener:
        // the WebView drops the one-shot stream (burning one-time links) and DownloadManager would
        // fetch the URL from the server without the worker, saving an HTML page. So a scripted
        // click on a same-origin link that no page handler took is
        // - fetched in the page when a worker controls it (the fetch passes the worker); an
        //   attachment response is saved, anything else is opened as before;
        // - dropped when it points into the scope of a worker that does not control the page
        //   (only a navigation would reach it): the page's own fallback (SkySend: blob) runs.
        private const val HOOK_JS = """(function(){if(window.__afdl)return;
var T='__TOKEN__',MAX=__MAX__,CH=1572864;function B(){return window.AdminForgeDownloads;}
var blobs=new Map();var oc=URL.createObjectURL,orv=URL.revokeObjectURL;
URL.createObjectURL=function(o){var u=oc.apply(URL,arguments);try{if(o instanceof Blob)blobs.set(u,o);}catch(e){}return u;};
URL.revokeObjectURL=function(u){setTimeout(function(){blobs.delete(u);try{orv.call(URL,u);}catch(e){}},60000);};
function fromData(u){var i=u.indexOf(',');if(i<0)throw new Error('bad data url');var meta=u.substring(5,i),d=u.substring(i+1);
var mime=meta.split(';')[0]||'application/octet-stream';if(/;base64$/i.test(meta)){var s=atob(d.replace(/\s/g,''));
var a=new Uint8Array(s.length);for(var k=0;k<s.length;k++)a[k]=s.charCodeAt(k);return new Blob([a],{type:mime});}
return new Blob([decodeURIComponent(d)],{type:mime});}
function getBlob(u){if(blobs.has(u))return Promise.resolve(blobs.get(u));
if(/^data:/i.test(u))return Promise.resolve().then(function(){return fromData(u);});
return fetch(u).then(function(r){return r.blob();});}
function part(b){return new Promise(function(res,rej){var r=new FileReader();r.onload=function(){var s=r.result;res(s.substring(s.indexOf(',')+1));};
r.onerror=function(){rej(r.error);};r.readAsDataURL(b);});}
function send(br,b,name,mime){var id=br.begin(T,name||'',b.type||mime||'',b.size);if(id<0)return;var off=0;
function next(){if(off>=b.size){br.end(T,id,true);return;}var s=b.slice(off,off+CH);off+=CH;
return part(s).then(function(c){if(!br.chunk(T,id,c))throw new Error('refused');return next();});}
return Promise.resolve().then(next).catch(function(){br.end(T,id,false);});}
function save(u,name,mime){var br=B();if(!br)return;getBlob(u).then(function(b){return send(br,b,name,mime);
}).catch(function(){br.end(T,-1,false);});}
var names=new Map();function note(a){try{var n=a.getAttribute('download');if(n&&/^https?:/i.test(a.href||'')){names.set(a.href,n);if(names.size>20)names.delete(names.keys().next().value);}}catch(e){}}
function dl(a){try{note(a);var h=a.href||'';if(!B()||!a.hasAttribute('download')||!/^(blob|data):/i.test(h))return false;
save(h,a.getAttribute('download'),a.type||'');return true;}catch(e){return false;}}
function cdName(cd){var m=/filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)/.exec(cd);if(m){try{return decodeURIComponent(m[1].trim());}catch(e){}}
m=/filename\s*=\s*"?([^";]+)"?/i.exec(cd);return m?m[1].trim():'';}
var scopes=[];function addScope(s){if(s&&scopes.indexOf(s)<0)scopes.push(s);}
try{var SC=window.ServiceWorkerContainer&&ServiceWorkerContainer.prototype;if(SC&&SC.register){var orr=SC.register;
SC.register=function(){var p=orr.apply(this,arguments);try{p.then(function(r){addScope(r&&r.scope);},function(){});}catch(e){}return p;};}
if(navigator.serviceWorker)navigator.serviceWorker.getRegistrations().then(function(rs){rs.forEach(function(r){addScope(r.scope);});},function(){});}catch(e){}
function swCand(a){try{var sw=navigator.serviceWorker;if(!B()||!sw)return 0;
if(a.hasAttribute('download')||(a.target&&a.target!=='_self'))return 0;var u=new URL(a.href,location.href);
if(u.origin!==location.origin||(u.pathname===location.pathname&&u.search===location.search))return 0;
if(sw.controller)return 1;for(var i=0;i<scopes.length;i++){if(u.href.indexOf(scopes[i])===0)return 2;}return 0;}catch(e){return 0;}}
function swFetch(h){var br=B();fetch(h,{credentials:'same-origin'}).then(function(r){var cd=r.headers.get('Content-Disposition')||'';
if(!/^\s*attachment/i.test(cd)){location.assign(h);return;}if(!r.ok){br.end(T,-1,false);return;}
var len=+(r.headers.get('Content-Length')||0);var mime=(r.headers.get('Content-Type')||'').split(';')[0];
var name=cdName(cd)||decodeURIComponent(new URL(r.url||h).pathname.split('/').pop()||'');
if(len>MAX){br.begin(T,name,mime,len);if(r.body)r.body.cancel();return;}
return r.blob().then(function(b){if(b.size===0)return;return send(br,b,name,mime);});
}).catch(function(){br.end(T,-1,false);});}
var ock=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){if(dl(this))return;
var m=swCand(this);if(m){if(!this.isConnected){if(m===1)swFetch(this.href);return;}this.__afSw=m;try{return ock.apply(this,arguments);}finally{this.__afSw=0;}}
return ock.apply(this,arguments);};
var ode=EventTarget.prototype.dispatchEvent;EventTarget.prototype.dispatchEvent=function(e){
if(e&&e.type==='click'&&this instanceof HTMLAnchorElement&&dl(this))return false;return ode.apply(this,arguments);};
window.addEventListener('click',function(e){if(e.defaultPrevented)return;var t=e.target;
var s=t&&t.closest?t.closest('a'):null;if(s&&s.__afSw){e.preventDefault();if(s.__afSw===1)swFetch(s.href);return;}
var a=t&&t.closest?t.closest('a[download]'):null;if(a&&dl(a))e.preventDefault();},false);
window.__afdl={fromUrl:function(u,mime,name){save(u,name,mime);},nameFor:function(u){return names.get(u)||null;}};})();"""
    }
}
