package de.adminforge.app

import android.content.Context
import android.os.Bundle
import android.os.Build
import android.content.Intent
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity

/**
 * Flags for bottom-nav "Home": bring the existing MainActivity to the front instead of stacking
 * a fresh one on every Home tap (each new instance re-ran onCreate, its sync and icon loads, and
 * Back then walked through duplicate home screens).
 */
const val HOME_NAV_FLAGS = Intent.FLAG_ACTIVITY_NO_ANIMATION or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

/** For tabs that may already be open below the current screen: reuse that instance. */
const val TAB_NAV_FLAGS = Intent.FLAG_ACTIVITY_NO_ANIMATION or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

open class BaseActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app switches screens instantly (bottom navigation). Android 14+ may ignore
        // overridePendingTransition() for some close transitions (e.g. the screens CLEAR_TOP
        // removes when Home is tapped), which made Home slide in; this per-activity override
        // disables the open/close animation for every screen.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
    }

    /**
     * Bottom-nav tab switch: opens [target] and closes this screen, both without animation.
     * FLAG_ACTIVITY_NO_ANIMATION only covers opening; closing this screen (and, for Home, the
     * screens CLEAR_TOP removes) would otherwise play the system's slide/fade transition.
     */
    protected fun switchTab(target: Intent) {
        startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    // The shared toolbar menu shows "Check for updates" on every screen, but only MainActivity and
    // WebActivity handled it; Status, News and Donate fall through to here.
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_update) {
            UpdateChecker.checkForUpdateInteractive(this)
            return true
        }
        // Shared toolbar menu: "Set up Private DNS" must work on every screen, not only Home.
        if (item.itemId == R.id.action_dns_setup) {
            ServiceActions.showDnsSetup(this)
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
