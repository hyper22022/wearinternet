package de.wearinternet.browser

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class SearchEngine(val id: String, val label: String, val template: String)

object SearchEngines {
    val all = listOf(
        SearchEngine("ddg_lite", "DuckDuckGo Lite (schnell)", "https://lite.duckduckgo.com/lite/?q=%s"),
        SearchEngine("ddg", "DuckDuckGo", "https://duckduckgo.com/?q=%s"),
        SearchEngine("startpage", "Startpage", "https://www.startpage.com/do/search?q=%s"),
        SearchEngine("brave", "Brave Search", "https://search.brave.com/search?q=%s"),
        SearchEngine("ecosia", "Ecosia", "https://www.ecosia.org/search?q=%s"),
        SearchEngine("qwant", "Qwant", "https://www.qwant.com/?q=%s"),
        SearchEngine("google", "Google", "https://www.google.com/search?q=%s"),
        SearchEngine("bing", "Bing", "https://www.bing.com/search?q=%s"),
    )

    fun byId(id: String?): SearchEngine = all.firstOrNull { it.id == id } ?: all.first()
}

/** Alle Einstellungen der App (lokal, privat, nicht im Backup). */
class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = sp.edit { putBoolean(key, v) }
    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun setInt(key: String, v: Int) = sp.edit { putInt(key, v) }

    // Suche & Start
    var searchEngine: String
        get() = sp.getString("search", SearchEngines.all.first().id) ?: SearchEngines.all.first().id
        set(v) = sp.edit { putString("search", v) }
    var homepage: String
        get() = sp.getString("homepage", "") ?: ""
        set(v) = sp.edit { putString("homepage", v) }

    // Darstellung
    var darkPages: Boolean get() = bool("dark_pages", true); set(v) = setBool("dark_pages", v)
    var fontInflation: Boolean get() = bool("font_inflation", true); set(v) = setBool("font_inflation", v)
    /** 0 = Systemeinstellung, sonst Prozent. */
    var fontScale: Int get() = int("font_scale", 0); set(v) = setInt("font_scale", v)
    /** Alle Seiten in der Desktop-Ansicht laden (wie am PC). */
    var desktopMode: Boolean get() = bool("desktop_mode", true); set(v) = setBool("desktop_mode", v)
    /** 0 = Gerät, sonst gewünschte Seitenbreite in CSS-Pixeln (wirkt nach Neustart). */
    var pageWidth: Int get() = int("page_width", 0); set(v) = setInt("page_width", v)
    /** Rand um die Webseite auf runden Displays: 0 = Vollbild … 4 = ganz sichtbar (siehe [Ui.INSET_LABELS]). */
    var roundInset: Int get() = int("round_inset", Ui.INSET_FULLY_VISIBLE); set(v) = setInt("round_inset", v)
    /** Doppeltipp-Zoom (auf Desktop-Seiten wartet jeder Tipp sonst ~0,3 s, ob ein zweiter folgt). */
    var doubleTapZoom: Boolean get() = bool("double_tap_zoom", true); set(v) = setBool("double_tap_zoom", v)
    var webFonts: Boolean get() = bool("web_fonts", true); set(v) = setBool("web_fonts", v)

    // Bedienung
    /** 1 = langsam … 4 = sehr schnell. */
    var rotarySpeed: Int get() = int("rotary_speed", 2); set(v) = setInt("rotary_speed", v)
    var rotaryHorizontal: Boolean get() = bool("rotary_horizontal", false); set(v) = setBool("rotary_horizontal", v)
    /** Alte Scroll-Methode für die Lünette (über die Seite statt über Geckos flüssiges Scrollen). */
    var rotaryCompat: Boolean get() = bool("rotary_compat", false); set(v) = setBool("rotary_compat", v)
    /** Seite am Rand mit dem Finger weiter schieben, damit abgeschnittene Ecken sichtbar werden. */
    var edgePan: Boolean get() = bool("edge_pan", true); set(v) = setBool("edge_pan", v)
    /** Erster Tipp in ein Eingabefeld wählt es nur aus (z. B. für Bitwarden), der zweite öffnet die Tastatur. */
    var keyboardOnSecondTap: Boolean get() = bool("kb_second_tap", true); set(v) = setBool("kb_second_tap", v)

    // Datenschutz & Sicherheit
    var httpsOnly: Boolean get() = bool("https_only", true); set(v) = setBool("https_only", v)
    var javaScript: Boolean get() = bool("javascript", true); set(v) = setBool("javascript", v)
    var privateMode: Boolean get() = bool("private_mode", false); set(v) = setBool("private_mode", v)
    var saveHistory: Boolean get() = bool("save_history", true); set(v) = setBool("save_history", v)
    var fingerprintProtection: Boolean get() = bool("fpp", true); set(v) = setBool("fpp", v)
    /** Strenger Tracking-Schutz (blockiert auch eingebettete Tracking-Inhalte; wirkt nach Neustart). */
    var strictTracking: Boolean get() = bool("strict_tracking", true); set(v) = setBool("strict_tracking", v)
    /** Inhaltsprozesse in isolierter Android-Sandbox – bei Mozilla noch experimentell (wirkt nach Neustart). */
    var isolatedProcess: Boolean get() = bool("isolated_process", false); set(v) = setBool("isolated_process", v)
    /** Website-Isolierung (Fission): jede Website in eigenem Prozess – experimentell, mehr Speicher (Neustart). */
    var siteIsolation: Boolean get() = bool("site_isolation", false); set(v) = setBool("site_isolation", v)

    // Akku
    /** Minuten im Hintergrund, nach denen die Seite geschlossen wird (Zustand bleibt gespeichert). */
    var backgroundTimeoutMin: Int get() = int("bg_timeout", 5); set(v) = setInt("bg_timeout", v)

    // Updates
    var autoUpdateCheck: Boolean get() = bool("auto_update", true); set(v) = setBool("auto_update", v)
    /** Gefundene Updates ohne Nachfrage installieren (beim Laden im WLAN, nie während die App offen ist). */
    var autoInstallUpdates: Boolean get() = bool("auto_install", true); set(v) = setBool("auto_install", v)
    /** Version, deren stille Installation Android abgelehnt hat (dann nur noch per Menü). */
    var autoInstallFailedCode: Int get() = int("auto_install_failed", 0); set(v) = setInt("auto_install_failed", v)
    /** Fertig geladene und geprüfte Update-APK. */
    var readyUpdateCode: Int get() = int("ready_code", 0); set(v) = setInt("ready_code", v)
    var readyUpdateFile: String
        get() = sp.getString("ready_file", "") ?: ""
        set(v) = sp.edit { putString("ready_file", v) }
    /** Zuletzt gestartete Version (für den Hinweis nach einem Update). */
    var lastSeenVersionCode: Int get() = int("last_seen_code", 0); set(v) = setInt("last_seen_code", v)
    var lastUpdateCheck: Long
        get() = sp.getLong("last_update_check", 0L)
        set(v) = sp.edit { putLong("last_update_check", v) }
    var lastExtensionUpdateCheck: Long
        get() = sp.getLong("last_ext_update_check", 0L)
        set(v) = sp.edit { putLong("last_ext_update_check", v) }
    var availableVersionCode: Int get() = int("avail_code", 0); set(v) = setInt("avail_code", v)
    var availableVersionName: String
        get() = sp.getString("avail_name", "") ?: ""
        set(v) = sp.edit { putString("avail_name", v) }

    // Erweiterungen
    var ublockSetupDone: Boolean get() = bool("ubo_setup", false); set(v) = setBool("ubo_setup", v)
    /** Frühere Einstellung "Ganze Seite" (nur noch zum Übernehmen). */
    fun extensionPageWide(id: String): Boolean = bool("ext_wide_$id", false)
    /** Gewählte Breite einer Erweiterungsseite in CSS-Pixeln (siehe [ExtensionPageActivity.widthFor]). */
    fun extensionPageWidth(id: String): Int? = if (sp.contains("ext_width_$id")) sp.getInt("ext_width_$id", 0) else null
    fun setExtensionPageWidth(id: String, css: Int) = setInt("ext_width_$id", css)

    /** Anteil der Bildschirmhöhe pro Lünetten-Raste. */
    fun rotaryFraction(): Double = when (rotarySpeed) {
        1 -> 0.10
        3 -> 0.28
        4 -> 0.40
        else -> 0.18
    }
}
