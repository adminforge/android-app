package de.adminforge.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast

/** Native extras for single services: DNS setup, copying server addresses, the long-press menu. */
object ServiceActions {

    const val DNS_LINK = "https://dnsforge.de"

    // Server addresses for services that are configured in other apps rather than opened.
    private val ADDRESSES = mapOf(
        "https://adminforge.de/service-stun-server" to "stun:relay.adminforge.de:443\nstun:relay2.adminforge.de:443",
        "https://adminforge.de/service-ntp" to "ntp1.adminforge.de\nntp2.adminforge.de\nntp3.adminforge.de"
    )

    fun addressesFor(service: Service): String? = ADDRESSES[service.link.trimEnd('/')]

    fun isDns(service: Service) = service.link.trimEnd('/') == DNS_LINK

    fun copy(context: Context, label: String, text: String, toastRes: Int = R.string.copy_toast) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        // Android 13+ shows its own clipboard confirmation; avoid a double message there.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || toastRes != R.string.copy_toast) {
            Toast.makeText(context, toastRes, Toast.LENGTH_SHORT).show()
        }
    }

    fun openInApp(activity: Activity, url: String) {
        val intent = Intent(activity, WebActivity::class.java)
        intent.putExtra("URL", url)
        intent.putExtra("FROM_HOME_SERVICE", true)
        intent.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        activity.startActivity(intent)
        activity.overridePendingTransition(0, 0)
    }

    /** Opens a URL in another app (browser); a toast instead of a crash if none is installed. */
    fun openExternal(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: android.content.ActivityNotFoundException) {
            Toast.makeText(context, R.string.no_app_found, Toast.LENGTH_SHORT).show()
        }
    }

    /** Long-press menu of a service card. */
    fun showMenu(activity: Activity, service: Service) {
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        fun add(label: Int, action: () -> Unit) { labels.add(activity.getString(label)); actions.add(action) }

        if (isDns(service)) add(R.string.dns_setup) { showDnsSetup(activity) }
        addressesFor(service)?.let { addr -> add(R.string.copy_addresses) { copy(activity, service.name, addr) } }
        if (service.detailUrl.isNotBlank() && service.detailUrl != service.link.trimEnd('/')) {
            add(R.string.service_more_info) { openInApp(activity, service.detailUrl) }
        }
        add(R.string.menu_open_browser) { openExternal(activity, service.link) }
        add(R.string.copy_link) { copy(activity, service.name, service.link) }
        add(R.string.share_link) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, service.name)
                .putExtra(Intent.EXTRA_TEXT, service.link)
            activity.startActivity(Intent.createChooser(send, null))
        }
        if (ShortcutHelper.canPinToHomeScreen(activity)) {
            add(R.string.add_to_home_screen) { ShortcutHelper.pinToHomeScreen(activity, service) }
        }

        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle(service.name)
            .setItems(labels.toTypedArray()) { _, which -> actions[which]() }
            .show()
    }

    // dnsforge.de variants for Android's "Private DNS" (DNS-over-TLS).
    private data class DnsVariant(val host: String, val label: Int)
    private val DNS_VARIANTS = listOf(
        DnsVariant("dnsforge.de", R.string.dns_variant_normal),
        DnsVariant("clean.dnsforge.de", R.string.dns_variant_clean),
        DnsVariant("hard.dnsforge.de", R.string.dns_variant_hard),
        DnsVariant("blank.dnsforge.de", R.string.dns_variant_blank)
    )

    /** Hostname Android currently uses for Private DNS, null if off/automatic or unknown. */
    private fun activePrivateDns(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        val fromNetwork = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.getLinkProperties(cm.activeNetwork)?.privateDnsServerName
        } catch (e: Exception) {
            null
        }
        if (fromNetwork != null) return fromNetwork
        // A VPN as active network (or no network at all) reports no Private DNS even when it is
        // configured; fall back to the system setting itself.
        return try {
            val resolver = context.contentResolver
            if (Settings.Global.getString(resolver, "private_dns_mode") == "hostname") {
                Settings.Global.getString(resolver, "private_dns_specifier")?.takeIf { it.isNotBlank() }
            } else null
        } catch (e: Exception) {
            null
        }
    }

    fun showDnsSetup(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            // "Private DNS" exists since Android 9; older devices need a per-app setup.
            androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(R.string.dns_setup)
                .setMessage(R.string.dns_setup_unsupported)
                .setPositiveButton(R.string.dns_setup_open_site) { _, _ -> openInApp(activity, DNS_LINK) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        val active = activePrivateDns(activity)
        val activeVariant = DNS_VARIANTS.indexOfFirst { it.host.equals(active, ignoreCase = true) }
        var selected = if (activeVariant >= 0) activeVariant else 0
        val status = when {
            activeVariant >= 0 -> activity.getString(R.string.dns_status_active, DNS_VARIANTS[activeVariant].host)
            active != null -> activity.getString(R.string.dns_status_other, active)
            else -> activity.getString(R.string.dns_status_off)
        }

        val builder = androidx.appcompat.app.AlertDialog.Builder(activity)
        val ctx = builder.context
        val items = DNS_VARIANTS.map { DialogLists.twoLine(ctx, activity.getString(it.label), it.host) }
        builder
            .setTitle(DialogLists.twoLine(ctx, activity.getString(R.string.dns_setup), status))
            .setSingleChoiceItems(DialogLists.adapter(ctx, items, singleChoice = true), selected) { _, which -> selected = which }
            .setPositiveButton(R.string.dns_setup_copy_and_open) { _, _ ->
                val host = DNS_VARIANTS[selected].host
                copy(activity, "Private DNS", host, R.string.dns_copied_hint)
                openNetworkSettings(activity)
            }
            // No third "dnsforge.de" button: with three the buttons stack vertically, and the
            // DNS Resolver card itself opens dnsforge.de.
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // There is no public intent for the Private DNS screen; the network settings page contains it
    // on stock Android and most OEM skins.
    private fun openNetworkSettings(context: Context) {
        for (action in listOf(Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS)) {
            try {
                context.startActivity(Intent(action))
                return
            } catch (e: android.content.ActivityNotFoundException) {
                // try the next one
            }
        }
    }
}
