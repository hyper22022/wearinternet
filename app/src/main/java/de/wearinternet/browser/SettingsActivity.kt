package de.wearinternet.browser

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import de.wearinternet.browser.update.AutoUpdate
import de.wearinternet.browser.update.Updater
import org.mozilla.geckoview.StorageController

class SettingsActivity : BaseActivity() {
    private lateinit var prefs: Prefs
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private var restartNeeded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val (s, l) = Ui.scrollList(this)
        scroll = s
        list = l
        setContentView(s)
        render()
    }

    override fun rotaryTarget(): View = scroll

    private fun live() = Gecko.applyLiveSettings(this)

    private fun needsRestart() {
        restartNeeded = true
        render()
    }

    private fun <T> choose(title: String, options: List<Pair<T, String>>, current: T, onPick: (T) -> Unit) {
        val idx = options.indexOfFirst { it.first == current }.coerceAtLeast(0)
        Ui.dialog(this)
            .setTitle(title)
            .setSingleChoiceItems(options.map { it.second }.toTypedArray(), idx) { d, which ->
                onPick(options[which].first)
                d.dismiss()
                render()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun render() {
        val y = scroll.scrollY
        list.removeAllViews()
        list.addHeader("Einstellungen", big = true)

        if (restartNeeded) {
            list.addChip("↻  Jetzt neu starten", "Einige Änderungen wirken erst nach Neustart") { restartApp() }.accent(true)
        }

        // --- Suche & Start
        list.addHeader("Suche & Start")
        val engine = SearchEngines.byId(prefs.searchEngine)
        list.addChip("Suchmaschine", engine.label) {
            choose("Suchmaschine", SearchEngines.all.map { it.id to it.label }, engine.id) { prefs.searchEngine = it }
        }
        list.addChip("Startseite", prefs.homepage.ifBlank { "Menü anzeigen" }) {
            Ui.textInput(this, "Startseite", prefs.homepage, "https://… (leer = Menü)", InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT) { input ->
                val t = input.trim()
                prefs.homepage = when {
                    t.isEmpty() -> ""
                    UrlUtils.isWebUrl(t) -> t
                    else -> UrlUtils.fromUserInput(t, prefs)?.takeIf { UrlUtils.isWebUrl(it) } ?: ""
                }
                render()
            }
        }

        // --- Darstellung
        list.addHeader("Darstellung")
        list.addToggle("Dunkle Seiten bevorzugen", "Spart Akku auf dem OLED-Display", prefs.darkPages) {
            prefs.darkPages = it; live()
        }
        list.addToggle("Text vergrößern", "Lesbarer Text auf Desktop-Seiten", prefs.fontInflation) {
            prefs.fontInflation = it; live()
        }
        val scales = listOf(0 to "System", 80 to "80 %", 90 to "90 %", 100 to "100 %", 115 to "115 %", 130 to "130 %", 150 to "150 %")
        list.addChip("Schriftgröße", scales.firstOrNull { it.first == prefs.fontScale }?.second ?: "System") {
            choose("Schriftgröße", scales, prefs.fontScale) { prefs.fontScale = it; live() }
        }
        list.addToggle("Desktop-Ansicht", "Alle Seiten wie am PC laden, mit Zoom", prefs.desktopMode) {
            prefs.desktopMode = it
            MainTab.setDesktopMode(it)
        }
        val widths = listOf(0 to "Uhr (Standard)", 320 to "320 px (kompakt)", 360 to "360 px (wie Handy)", 412 to "412 px (breit)")
        list.addChip("Seitenbreite", (widths.firstOrNull { it.first == prefs.pageWidth }?.second ?: "Uhr") + " · Neustart") {
            choose("Seitenbreite", widths, prefs.pageWidth) { prefs.pageWidth = it; needsRestart() }
        }
        val insets = Ui.INSET_LABELS.mapIndexed { i, label -> i to label }
        list.addChip(
            "Rand für runde Anzeige",
            Ui.INSET_LABELS.getOrElse(prefs.roundInset) { Ui.INSET_LABELS.last() } +
                if (prefs.roundInset == Ui.INSET_FULLY_VISIBLE) " · nichts wird abgeschnitten" else "",
        ) {
            choose("Rand für runde Anzeige", insets, prefs.roundInset) {
                prefs.roundInset = it
                // Eine feste Seitenbreite wird beim Start aus der sichtbaren Breite berechnet.
                if (prefs.pageWidth > 0) needsRestart()
            }
        }
        list.addToggle("Web-Schriftarten laden", "Aus = schneller, weniger Daten", prefs.webFonts) {
            prefs.webFonts = it; live()
        }

        // --- Bedienung
        list.addHeader("Bedienung")
        val speeds = listOf(1 to "Langsam", 2 to "Normal", 3 to "Schnell", 4 to "Sehr schnell")
        list.addChip("Lünetten-Tempo", speeds.firstOrNull { it.first == prefs.rotarySpeed }?.second ?: "Normal") {
            choose("Lünetten-Tempo", speeds, prefs.rotarySpeed) { prefs.rotarySpeed = it }
        }
        list.addToggle("Lünette scrollt waagerecht", null, prefs.rotaryHorizontal) { prefs.rotaryHorizontal = it }
        list.addToggle("Lünette: Kompatibilitätsmodus", "Nur einschalten, falls die Lünette die Seite nicht scrollt", prefs.rotaryCompat) {
            prefs.rotaryCompat = it
        }
        list.addToggle("Tastatur erst beim 2. Tipp", "1. Tipp wählt das Feld (Bitwarden-Auswahl bleibt sichtbar), 2. Tipp öffnet die Tastatur", prefs.keyboardOnSecondTap) {
            prefs.keyboardOnSecondTap = it
        }
        list.addToggle("Über den Rand schieben", "Am Seitenrand weiterwischen zeigt abgeschnittene Ecken (nicht bei „Ganz sichtbar“)", prefs.edgePan) {
            prefs.edgePan = it
        }
        list.addToggle("Doppeltipp-Zoom", "Aus = Links auf Desktop-Seiten reagieren ~0,3 s schneller", prefs.doubleTapZoom) {
            prefs.doubleTapZoom = it; live()
        }

        // --- Datenschutz & Sicherheit
        list.addHeader("Datenschutz & Sicherheit")
        list.addToggle("Nur HTTPS", "Unverschlüsselte Seiten nur nach Rückfrage", prefs.httpsOnly) {
            prefs.httpsOnly = it; live()
        }
        list.addToggle("JavaScript", "Aus = sicherer & sparsamer, viele Seiten gehen dann nicht", prefs.javaScript) {
            prefs.javaScript = it; live()
        }
        list.addToggle("Privater Modus", "Kein Verlauf, Cookies nur bis zum Schließen", prefs.privateMode) {
            prefs.privateMode = it
            MainTab.recreate(this)
        }
        list.addToggle("Verlauf speichern", null, prefs.saveHistory) { prefs.saveHistory = it }
        list.addToggle("Strenger Tracking-Schutz", "Aus, falls Seiten nicht richtig laden · Neustart", prefs.strictTracking) {
            prefs.strictTracking = it; needsRestart()
        }
        list.addToggle("Fingerprinting-Schutz", "Erschwert Wiedererkennung durch Websites", prefs.fingerprintProtection) {
            prefs.fingerprintProtection = it; live()
        }
        list.addChip("🗑  Browserdaten löschen", "Cookies, Cache, Speicher, Verlauf, Sitzung") { clearData() }
        list.addNote("Immer aktiv: Tracking-Schutz, vollständiger Cookie-Schutz, Phishing-/Malware-Schutz, keine Kamera-/Mikrofon-/Standortfreigaben, keine externen App-Links.")
        list.addHeader("Experimentell (Neustart)")
        list.addToggle("Website-Isolierung", "Jede Website in eigenem Prozess · mehr Speicher", prefs.siteIsolation) {
            prefs.siteIsolation = it; needsRestart()
        }
        list.addToggle("Isolierte Inhaltsprozesse", "Zusätzliche Android-Sandbox · kann instabil sein", prefs.isolatedProcess) {
            prefs.isolatedProcess = it; needsRestart()
        }

        // --- Akku
        list.addHeader("Akku")
        val timeouts = listOf(1 to "1 Minute", 5 to "5 Minuten", 15 to "15 Minuten", 60 to "1 Stunde")
        list.addChip(
            "Seite im Hintergrund schließen nach",
            timeouts.firstOrNull { it.first == prefs.backgroundTimeoutMin }?.second ?: "${prefs.backgroundTimeoutMin} Minuten",
        ) {
            choose("Seite schließen nach", timeouts, prefs.backgroundTimeoutMin) { prefs.backgroundTimeoutMin = it }
        }
        list.addNote("Im Hintergrund oder bei ausgeschaltetem Display wird die Seite sofort pausiert.")

        // --- Updates
        if (BuildConfig.UPDATER_ENABLED) {
            list.addHeader("Updates")
            if (Updater.isConfigured()) {
                list.addToggle("Nach Updates suchen", "Beim Öffnen und beim Laden im WLAN", prefs.autoUpdateCheck) {
                    prefs.autoUpdateCheck = it
                    AutoUpdate.ensureScheduled(this)
                    render()
                }
                if (prefs.autoUpdateCheck) {
                    list.addToggle("Automatisch installieren", "Ohne Nachfrage, nur beim Laden im WLAN und nie während du browst", prefs.autoInstallUpdates) {
                        prefs.autoInstallUpdates = it
                        if (it && Updater.availableUpdateName(this) != null) AutoUpdate.scheduleSoon(this)
                    }
                }
                val available = Updater.availableUpdateName(this)
                if (available != null) {
                    list.addChip("⬇  Update auf $available installieren") { Updater.install(this) }.accent(true)
                } else {
                    list.addChip("Jetzt nach Updates suchen") {
                        Ui.toast(this, "Suche …")
                        Updater.checkInBackground(this, force = true) { found ->
                            if (!isFinishing) {
                                Ui.toast(this, if (found) "Update gefunden" else "Kein Update verfügbar")
                                render()
                            }
                        }
                    }
                }
            } else {
                list.addNote("Updater nicht eingerichtet (Repo fehlt beim Bauen).")
            }
        }

        // --- Info
        list.addHeader("Info")
        val ublock = Extensions.installed[Extensions.UBLOCK_ID]
        list.addNote(
            "WearInternet ${BuildConfig.VERSION_NAME}\nGeckoView ${BuildConfig.GECKOVIEW_VERSION}" +
                (ublock?.let { "\nuBlock Origin ${it.metaData.version}" + if (!it.metaData.enabled) " (aus)" else "" } ?: "")
        )
        list.addChip("↻  App neu starten") { restartApp() }

        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun clearData() {
        Ui.confirm(
            this,
            "Alle Browserdaten löschen?",
            "Cookies, Logins, Cache, Website-Speicher, Verlauf und die offene Seite werden gelöscht. Lesezeichen bleiben.",
            "Löschen",
        ) {
            val runtime = Gecko.runtime(this)
            runtime.storageController.clearData(StorageController.ClearFlags.ALL).accept({ _ ->
                Store.history(this).clear()
                MainTab.reset(this)
                Ui.toast(this, "Browserdaten gelöscht")
            }, { _ -> Ui.toast(this, "Löschen fehlgeschlagen") })
        }
    }

    private fun restartApp() {
        MainTab.persistState()
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        val component = intent.component ?: return
        Ui.toast(this, "Starte neu …")
        // Kurz warten, damit der Seitenzustand fertig gespeichert ist.
        scroll.postDelayed({
            startActivity(Intent.makeRestartActivityTask(component))
            Runtime.getRuntime().exit(0)
        }, 500)
    }
}
