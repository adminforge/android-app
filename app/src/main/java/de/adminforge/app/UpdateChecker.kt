package de.adminforge.app

import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object UpdateChecker {
    private const val GITEA_RELEASES_API = "https://git.adminforge.de/api/v1/repos/adminforge/android-app/releases?limit=1"
    private const val RAW_FILE_BASE = "https://git.adminforge.de/adminforge/android-app/raw/tag"
    private const val TRUSTED_DOWNLOAD_HOST = "git.adminforge.de"

    /**
     * version.json's downloadUrl is otherwise unvalidated app-controlled data (from a release
     * asset on this Gitea instance); Android's own signature check is the real backstop against
     * installing a malicious APK, but restricting the host closes off a redirect via a tampered
     * or unreviewed version.json before we ever download anything.
     */
    private fun isTrustedDownloadUrl(downloadUrl: String): Boolean {
        if (downloadUrl.isEmpty()) return false
        val url = try { URL(downloadUrl) } catch (e: Exception) { return false }
        return url.protocol == "https" && url.host == TRUSTED_DOWNLOAD_HOST
    }
    
    // session flag to prevent redundant checks on every activity navigation
    private var hasCheckedThisSession = false
    
    fun checkSilently(context: Context) {
        thread {
            try {
                val json = fetchLatestVersionInfo() ?: return@thread
                val latestCode = json.optInt("versionCode", 0)
                val currentCode = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
                if (latestCode > currentCode) {
                    Log.d("UpdateChecker", "New update detected silently: Code $latestCode")
                }
            } catch (e: Exception) {
                Log.e("UpdateChecker", "Silent check failed", e)
            }
        }
    }

    fun checkOnStartup(context: Context) {
        if (hasCheckedThisSession) return
        hasCheckedThisSession = true
        
        thread {
            try {
                val json = fetchLatestVersionInfo() ?: return@thread
                val latestCode = json.optInt("versionCode", 0)
                val currentCode = context.packageManager.getPackageInfo(context.packageName, 0).versionCode
                
                if (latestCode > currentCode) {
                    Handler(Looper.getMainLooper()).post {
                        try {
                            showUpdateDialog(context, json)
                        } catch (e: Exception) {
                            Log.e("UpdateChecker", "Could not show update dialog on startup", e)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("UpdateChecker", "Startup check failed", e)
            }
        }
    }

    fun checkForUpdateInteractive(context: Context) {
        val progressDialog = ProgressDialog(context)
        progressDialog.setMessage(context.getString(R.string.checking_for_updates))
        progressDialog.setCancelable(false)
        progressDialog.show()

        thread {
            try {
                val json = fetchLatestVersionInfo()
                
                Handler(Looper.getMainLooper()).post {
                    // The user can navigate away (e.g. press Back) during the up-to-5s network
                    // round trip; dismiss()/AlertDialog.show() on a finished activity throws.
                    try {
                        progressDialog.dismiss()
                        if (json != null) {
                            val latestCode = json.optInt("versionCode", 0)
                            val currentCode = context.packageManager.getPackageInfo(context.packageName, 0).versionCode

                            if (latestCode > currentCode) {
                                showUpdateDialog(context, json)
                            } else {
                                Toast.makeText(context, context.getString(R.string.no_updates_found), Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(context, context.getString(R.string.update_check_failed), Toast.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        Log.e("UpdateChecker", "Could not show update result", e)
                    }
                }
            } catch (e: Exception) {
                Log.e("UpdateChecker", "Interactive check failed", e)
                Handler(Looper.getMainLooper()).post {
                    try {
                        progressDialog.dismiss()
                        Toast.makeText(context, context.getString(R.string.update_check_failed), Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Log.e("UpdateChecker", "Could not show update-check failure", e)
                    }
                }
            }
        }
    }

    private fun fetchLatestVersionInfo(): org.json.JSONObject? {
        return try {
            // 1. Get latest release from API
            val releasesJsonStr = fetchUrl(GITEA_RELEASES_API) ?: return null
            val releases = org.json.JSONArray(releasesJsonStr)
            if (releases.length() == 0) return null
            
            val latestRelease = releases.getJSONObject(0)
            val tagName = latestRelease.getString("tag_name")
            
            // 2. Fetch version.json from that specific tag
            val versionJsonUrl = "$RAW_FILE_BASE/$tagName/version.json"
            val versionJsonStr = fetchUrl(versionJsonUrl) ?: return null
            org.json.JSONObject(versionJsonStr)
        } catch (e: Exception) {
            Log.e("UpdateChecker", "Error fetching version info", e)
            null
        }
    }

    private fun fetchUrl(urlStr: String): String? {
        return try {
            val url = URL(urlStr)
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        }
    }

    private fun showUpdateDialog(context: Context, json: org.json.JSONObject) {
        val versionName = json.optString("versionName", context.getString(R.string.lang_en)) // Just use something as fallback
        val downloadUrl = json.optString("downloadUrl", "")

        androidx.appcompat.app.AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.new_update_available, versionName))
            .setMessage(context.getString(R.string.update_message))
            .setPositiveButton(context.getString(R.string.install)) { _, _ ->
                if (isTrustedDownloadUrl(downloadUrl)) {
                    downloadAndInstall(context, downloadUrl)
                } else {
                    val releaseUrl = "https://git.adminforge.de/adminforge/android-app/releases"
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl))
                    context.startActivity(intent)
                }
            }
            .setNegativeButton(context.getString(R.string.later), null)
            .show()
    }

    private fun downloadAndInstall(context: Context, downloadUrl: String) {
        if (!isTrustedDownloadUrl(downloadUrl)) {
            Log.e("UpdateChecker", "Refusing to download update from untrusted host: $downloadUrl")
            return
        }

        val progressDialog = ProgressDialog(context)
        progressDialog.setMessage(context.getString(R.string.downloading_update))
        progressDialog.setIndeterminate(false)
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
        progressDialog.max = 100
        progressDialog.setCancelable(false)
        progressDialog.show()

        thread {
            try {
                val url = URL(downloadUrl)
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.connect()

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw Exception("Server returned HTTP ${connection.responseCode}")
                }
                // HttpURLConnection follows https->https redirects to any host, so the trusted-host
                // check on downloadUrl alone isn't enough: verify where we actually ended up.
                if (!isTrustedDownloadUrl(connection.url.toString())) {
                    connection.disconnect()
                    throw Exception("Download redirected to untrusted host ${connection.url.host}")
                }

                val fileLength = connection.contentLength
                // Internal storage on purpose: on API 24-28 any app holding READ/WRITE_EXTERNAL_STORAGE
                // can write into another app's getExternalFilesDir, which would let it swap this APK
                // between download and install. FileProvider serves it via the files-path entry.
                val updateDir = File(context.filesDir, "updates")
                if (!updateDir.exists()) updateDir.mkdirs()
                val apkFile = File(updateDir, "adminforge-update.apk")
                // use{}: both streams are closed on a failed/aborted download too.
                connection.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val data = ByteArray(4096)
                        var total: Long = 0
                        var lastPercent = -1
                        var count: Int
                        while (input.read(data).also { count = it } != -1) {
                            total += count.toLong()
                            output.write(data, 0, count)
                            val percent = if (fileLength > 0) (total * 100 / fileLength).toInt() else -1
                            if (percent != lastPercent) {
                                lastPercent = percent
                                Handler(Looper.getMainLooper()).post {
                                    runCatching { progressDialog.progress = percent }
                                }
                            }
                        }
                    }
                }

                Handler(Looper.getMainLooper()).post {
                    dismissSafely(progressDialog)
                    // The activity may be gone by now (rotation, dark mode, split screen):
                    // start the installer from the application context.
                    installApk(context.applicationContext, apkFile)
                }
            } catch (e: Exception) {
                Log.e("UpdateChecker", "Download failed", e)
                Handler(Looper.getMainLooper()).post {
                    dismissSafely(progressDialog)
                    val app = context.applicationContext
                    Toast.makeText(app, LocaleHelper.onAttach(app).getString(R.string.download_failed, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // dismiss() on a dialog whose activity was destroyed meanwhile throws IllegalArgumentException.
    private fun dismissSafely(dialog: android.app.Dialog) {
        try {
            if (dialog.isShowing) dialog.dismiss()
        } catch (e: Exception) {
            // window already gone with its activity
        }
    }

    private fun installApk(context: Context, file: File) {
        try {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW)
            intent.setDataAndType(contentUri, "application/vnd.android.package-archive")
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e("UpdateChecker", "Install failed", e)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, LocaleHelper.onAttach(context).getString(R.string.install_failed, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }
}
