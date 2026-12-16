package eu.kanade.tachiyomi.extension.en.koharu

import android.content.SharedPreferences
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat

/** Preference keys. They live in the source-scoped SharedPreferences file `source_<sourceId>`. */
internal const val KEY_BASE_URL = "server_url"
internal const val KEY_TOKEN = "token"
internal const val KEY_CF_CLIENT_ID = "cf_access_client_id"
internal const val KEY_CF_CLIENT_SECRET = "cf_access_client_secret"
internal const val KEY_PAGES_VARIANT = "pages_variant"
internal const val KEY_LIST_OTHER_VARIANT = "list_other_variants"
internal const val KEY_SHOW_UNTRANSLATED = "show_untranslated"

/** Immutable snapshot of the source settings, read fresh from [SharedPreferences]. */
internal data class KoharuSettings(
    /** Normalised base URL, never blank (falls back to [DEFAULT_BASE_URL]). */
    val baseUrl: String,
    val token: String,
    val cfClientId: String,
    val cfClientSecret: String,
    /** false = translated pages by default, true = original pages by default. */
    val preferOriginal: Boolean,
    val listOtherVariant: Boolean,
    val showUntranslated: Boolean,
) {
    companion object {
        fun read(prefs: SharedPreferences): KoharuSettings = KoharuSettings(
            baseUrl = normalizeBaseUrl(prefs.getString(KEY_BASE_URL, null).orEmpty())
                .ifBlank { DEFAULT_BASE_URL },
            token = prefs.getString(KEY_TOKEN, null).orEmpty().trim(),
            cfClientId = prefs.getString(KEY_CF_CLIENT_ID, null).orEmpty().trim(),
            cfClientSecret = prefs.getString(KEY_CF_CLIENT_SECRET, null).orEmpty().trim(),
            preferOriginal = prefs.getString(KEY_PAGES_VARIANT, null) == VARIANT_ORIGINAL,
            listOtherVariant = prefs.getBoolean(KEY_LIST_OTHER_VARIANT, false),
            showUntranslated = prefs.getBoolean(KEY_SHOW_UNTRANSLATED, true),
        )
    }
}

/**
 * Builds the settings screen shown behind the gear icon on the Koharu source page. Mihon backs
 * this screen with the same `source_<id>` SharedPreferences file the source reads, so the
 * widgets persist automatically (no manual listeners needed for storage).
 */
internal fun PreferenceScreen.addKoharuPreferences(prefs: SharedPreferences) {
    val context = this.context

    // Note: no plain-text header Preference here, because the tachiyomix 1.6 stub of
    // androidx.preference.Preference has no public (Context) constructor. The "Server URL"
    // summary carries the hint instead.
    addPreference(
        EditTextPreference(context).apply {
            key = KEY_BASE_URL
            title = "Server URL"
            dialogTitle = "Server URL"
            setDefaultValue(DEFAULT_BASE_URL)
            summary = prefs.getString(KEY_BASE_URL, null).orEmpty().ifBlank {
                "$DEFAULT_BASE_URL  (start koharu-bridge on the PC first)"
            }
            setOnPreferenceChangeListener { pref, newValue ->
                pref.summary = normalizeBaseUrl(newValue?.toString().orEmpty()).ifBlank { DEFAULT_BASE_URL }
                true
            }
        },
    )

    addPreference(
        EditTextPreference(context).apply {
            key = KEY_TOKEN
            title = "Bearer token"
            dialogTitle = "Bearer token"
            summary = "Sent as \"Authorization: Bearer <token>\" on every request"
            setDefaultValue("")
        },
    )

    addPreference(
        EditTextPreference(context).apply {
            key = KEY_CF_CLIENT_ID
            title = "CF-Access-Client-Id"
            dialogTitle = "CF-Access-Client-Id"
            summary = "Optional: Cloudflare Access service token id (sent when not blank)"
            setDefaultValue("")
        },
    )

    addPreference(
        EditTextPreference(context).apply {
            key = KEY_CF_CLIENT_SECRET
            title = "CF-Access-Client-Secret"
            dialogTitle = "CF-Access-Client-Secret"
            summary = "Optional: Cloudflare Access service token secret (sent when not blank)"
            setDefaultValue("")
        },
    )

    addPreference(
        ListPreference(context).apply {
            key = KEY_PAGES_VARIANT
            title = "Pages"
            // "%s" is replaced by the selected entry ("Translated" / "Original") by ListPreference.
            summary = "%s"
            entries = arrayOf("Translated", "Original")
            entryValues = arrayOf(VARIANT_TRANSLATED, VARIANT_ORIGINAL)
            setDefaultValue(VARIANT_TRANSLATED)
        },
    )

    addPreference(
        SwitchPreferenceCompat(context).apply {
            key = KEY_LIST_OTHER_VARIANT
            title = "List originals as separate chapters"
            summary = "Also list the other page variant as its own chapter: \"<title> [JP]\" for originals, " +
                "\"<title> [TL]\" for translations. Main entries follow the Pages choice."
            setDefaultValue(false)
        },
    )

    addPreference(
        SwitchPreferenceCompat(context).apply {
            key = KEY_SHOW_UNTRANSLATED
            title = "Show untranslated chapters"
            summary = "When off, chapters without translated pages are hidden from the chapter list"
            setDefaultValue(true)
        },
    )
}
