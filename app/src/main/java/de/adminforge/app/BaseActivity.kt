package de.adminforge.app

import android.content.Context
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

open class BaseActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.onAttach(newBase))
    }

    // The shared toolbar menu shows "Check for updates" on every screen, but only MainActivity and
    // WebActivity handled it; Status, News and Donate fall through to here.
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_update) {
            UpdateChecker.checkForUpdateInteractive(this)
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
