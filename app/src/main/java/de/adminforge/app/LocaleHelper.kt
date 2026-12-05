package de.adminforge.app

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * In-app language. Until the user picks one in Settings, the app follows the system language
 * (nothing is stored). Earlier versions stored the system language on first launch, which froze
 * the app in that language even after the phone's language was changed.
 */
object LocaleHelper {
    private const val SELECTED_LANGUAGE = "Locale.Helper.Selected.Language"

    /** Context in the language the user picked; the unchanged context when following the system. */
    fun onAttach(context: Context): Context {
        val lang = getPersistedData(context) ?: return context
        return updateResources(context, lang)
    }

    /** The picked language code, or "" when the app follows the system language. */
    fun getLanguage(context: Context): String = getPersistedData(context) ?: ""

    /** Called when the user picks a language in Settings. */
    fun setLocale(context: Context, language: String): Context {
        persist(context, language)
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language))
        if (language.isBlank()) {
            // Back to the system language: nothing stored, no override.
            Locale.setDefault(android.content.res.Resources.getSystem().configuration.locales[0])
            return context
        }
        return updateResources(context, language)
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("adminforge_prefs", Context.MODE_PRIVATE)

    private fun getPersistedData(context: Context): String? =
        prefs(context).getString(SELECTED_LANGUAGE, null)?.takeIf { it.isNotBlank() }

    private fun persist(context: Context, language: String) {
        prefs(context).edit().putString(SELECTED_LANGUAGE, language).apply()
    }

    private fun updateResources(context: Context, language: String): Context {
        val locale = Locale(language)
        Locale.setDefault(locale)
        // Copy instead of mutating the shared configuration object of the base context.
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocale(locale)
        configuration.setLayoutDirection(locale)
        return context.createConfigurationContext(configuration)
    }
}
