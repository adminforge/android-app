package de.adminforge.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import org.unifiedpush.android.connector.UnifiedPush

class SettingsActivity : BaseActivity(), SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var prefs: SharedPreferences
    private lateinit var switchNotifications: SwitchCompat
    private lateinit var switchFavoritesOnly: SwitchCompat
    private lateinit var textDistributor: TextView
    private lateinit var btnPickDistributor: Button
    private lateinit var btnTestNotification: Button
    private lateinit var cardUnifiedPush: View
    private lateinit var labelUnifiedPush: View
    private lateinit var textBatteryStatus: TextView
    private lateinit var btnRequestBatteryExemption: Button

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            enableNotifications()
            registerUnifiedPush()
            updateVisibility(true)
        } else {
            switchNotifications.isChecked = false
            prefs.edit().putBoolean("notifications_enabled", false).apply()
            updateVisibility(false)
            Toast.makeText(this, getString(R.string.permission_required), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayShowTitleEnabled(false)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.navigationIcon?.mutate()?.let {
            it.setTint(android.graphics.Color.WHITE)
        }
        toolbar.setNavigationOnClickListener { finish() }

        switchNotifications = findViewById(R.id.switch_notifications)
        switchFavoritesOnly = findViewById(R.id.switch_favorites_only)
        // Green when on: in the brand grey "on" and "off" looked almost the same.
        for (sw in listOf(switchNotifications, switchFavoritesOnly)) {
            sw.thumbTintList = androidx.core.content.ContextCompat.getColorStateList(this, R.color.switch_thumb)
            sw.trackTintList = androidx.core.content.ContextCompat.getColorStateList(this, R.color.switch_track)
        }
        textDistributor = findViewById(R.id.text_distributor)
        btnPickDistributor = findViewById(R.id.btn_pick_distributor)
        btnTestNotification = findViewById(R.id.btn_test_notification)
        cardUnifiedPush = findViewById(R.id.card_unified_push)
        labelUnifiedPush = findViewById(R.id.label_unified_push)
        textBatteryStatus = findViewById(R.id.text_battery_status)
        btnRequestBatteryExemption = findViewById(R.id.btn_request_battery_exemption)

        val notificationsEnabled = prefs.getBoolean("notifications_enabled", false)
        switchNotifications.isChecked = notificationsEnabled
        updateVisibility(notificationsEnabled)

        switchNotifications.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                checkNotificationPermissionAndRegister()
            } else {
                prefs.edit().putBoolean("notifications_enabled", false).apply()
                updateVisibility(false)
                unregisterUnifiedPush()
            }
        }

        switchFavoritesOnly.isChecked = prefs.getBoolean("notify_favorites_only", false)
        switchFavoritesOnly.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("notify_favorites_only", isChecked).apply()
            // Recount right away so the status badge matches the new setting.
            StatusPoller.forceFetch(this)
        }

        btnPickDistributor.setOnClickListener {
            showDistributorPicker()
        }

        btnTestNotification.setOnClickListener {
            NotificationHelper.showNotification(
                this, 
                getString(R.string.test_notification_title), 
                getString(R.string.test_notification_body)
            )
            Toast.makeText(this, getString(R.string.test_sent), Toast.LENGTH_SHORT).show()
        }

        btnRequestBatteryExemption.setOnClickListener {
            requestBatteryExemption()
        }

        findViewById<View>(R.id.card_language).setOnClickListener {
            showLanguagePicker()
        }

        updateStatus()
        updateBatteryStatus()
        updateLanguageLabel()
    }

    private fun updateLanguageLabel() {
        val lang = LocaleHelper.getLanguage(this)
        val label = when (lang) {
            "de" -> getString(R.string.lang_de)
            "en" -> getString(R.string.lang_en)
            else -> getString(R.string.lang_system)
        }
        findViewById<TextView>(R.id.text_current_language).text = label
    }

    private fun showLanguagePicker() {
        // "" = follow the system language again (LocaleHelper stores nothing then).
        val languages = arrayOf(getString(R.string.lang_system), getString(R.string.lang_de), getString(R.string.lang_en))
        val codes = arrayOf("", "de", "en")
        
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.section_language))
            .setItems(languages) { _, which ->
                val selected = codes[which]
                LocaleHelper.setLocale(this, selected)
                
                // Restart to apply
                val intent = Intent(this, MainActivity::class.java)
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(intent)
                finish()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun updateBatteryStatus() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val isIgnoring = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            powerManager.isIgnoringBatteryOptimizations(packageName)
        } else {
            true
        }

        if (isIgnoring) {
            textBatteryStatus.text = getString(R.string.battery_status_exempt)
            textBatteryStatus.setTextColor(android.graphics.Color.GREEN)
            btnRequestBatteryExemption.visibility = View.GONE
        } else {
            textBatteryStatus.text = getString(R.string.battery_status_active)
            textBatteryStatus.setTextColor(android.graphics.Color.YELLOW)
            btnRequestBatteryExemption.visibility = View.VISIBLE
        }
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = android.net.Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (e: Exception) {
                // Fallback to general battery settings if direct request fails
                val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                startActivity(intent)
            }
        }
    }

    /**
     * Turning notifications on used to only flip the pref; the background poll chain was only
     * ever scheduled from MainActivity.onCreate, so nothing polled until the next cold start.
     */
    private fun enableNotifications() {
        prefs.edit().putBoolean("notifications_enabled", true).apply()
        NotificationWorker.schedule(this)
        NotificationWorker.runOnce(this)
    }

    private fun checkNotificationPermissionAndRegister() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            when {
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED -> {
                    enableNotifications()
                    updateVisibility(true)
                    registerUnifiedPush()
                }
                else -> {
                    requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        } else {
            enableNotifications()
            updateVisibility(true)
            registerUnifiedPush()
        }
    }

    private fun updateVisibility(enabled: Boolean) {
        val visibility = if (enabled) View.VISIBLE else View.GONE
        cardUnifiedPush.visibility = visibility
        labelUnifiedPush.visibility = visibility
        btnTestNotification.visibility = visibility
    }

    private fun showDistributorPicker() {
        val distributors = UnifiedPush.getDistributors(this)
        if (distributors.isEmpty()) {
            showNoDistributorDialog()
        } else {
            val names = distributors.map { 
                try {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString()
                } catch (e: Exception) {
                    it
                }
            }.toTypedArray()

            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.title_distributor_picker))
                .setItems(names) { _, which ->
                    val selected = distributors[which]
                    
                    // Cleanup old subscription attempt
                    unregisterUnifiedPush()
                    
                    UnifiedPush.saveDistributor(this, selected)
                    
                    // Force a small delay or ensure registration is clean
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        UnifiedPush.register(this)
                        updateStatus()
                    }, 200)
                    
                    Toast.makeText(this, getString(R.string.selected_format, names[which]), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .setNeutralButton(getString(R.string.more_info)) { _, _ ->
                    showNoDistributorDialog()
                }
                .show()
        }
    }

    private fun showNoDistributorDialog() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.distributor_find_title))
            .setMessage(getString(R.string.distributor_find_message))
            .setPositiveButton("ntfy (Play Store)") { _, _ ->
                ServiceActions.openExternal(this, "https://play.google.com/store/apps/details?id=io.heckel.ntfy")
            }
            .setNeutralButton("ntfy (F-Droid)") { _, _ ->
                ServiceActions.openExternal(this, "https://f-droid.org/en/packages/io.heckel.ntfy/")
            }
            .setNegativeButton(getString(R.string.distributor_other)) { _, _ ->
                ServiceActions.openExternal(this, "https://unifiedpush.org/users/distributors/")
            }
            .show()
    }

    private fun updateStatus() {
        val distributor = UnifiedPush.getSavedDistributor(this) ?: UnifiedPush.getAckDistributor(this)
        
        if (!distributor.isNullOrEmpty()) {
            val name = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(distributor, 0)).toString()
            } catch (e: Exception) {
                distributor
            }
            textDistributor.text = getString(R.string.distributor_format, name)
        } else {
            textDistributor.text = getString(R.string.distributor_none)
        }
    }

    private fun registerUnifiedPush() {
        UnifiedPush.register(this)
        NotificationHelper.createNotificationChannel(this)
        updateStatus()
    }

    private fun unregisterUnifiedPush() {
        UnifiedPush.unregister(this)
        prefs.edit().remove("unified_push_endpoint").apply()
        updateStatus()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == "unified_push_endpoint" || key == "notifications_enabled") {
            runOnUiThread {
                updateStatus()
                updateVisibility(prefs.getBoolean("notifications_enabled", false))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(this)
        updateStatus()
        updateBatteryStatus()
        
        // Safety check: if enabled but waiting for endpoint, try re-registering
        if (switchNotifications.isChecked && prefs.getString("unified_push_endpoint", null).isNullOrEmpty()) {
            val dist = UnifiedPush.getSavedDistributor(this)
            if (!dist.isNullOrEmpty()) {
                UnifiedPush.register(this)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
    }
}
