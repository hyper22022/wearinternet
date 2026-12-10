package de.wearinternet.browser

import android.content.Context
import android.os.Process
import androidx.annotation.MainThread
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** Hält die eine GeckoRuntime der App (es darf pro Prozess nur eine geben). */
object Gecko {
    private var instance: GeckoRuntime? = null

    @MainThread
    fun runtime(context: Context): GeckoRuntime {
        instance?.let { return it }
        val app = context.applicationContext
        val prefs = Prefs(app)

        val strict = prefs.strictTracking
        val contentBlocking = ContentBlocking.Settings.Builder()
            // Tracking-Schutz wie "Streng" in Firefox (inkl. Fingerprinter, Kryptominer, Tracking-Inhalte).
            // "Standard" blockiert weiterhin Werbe-, Analyse- und Social-Tracker sowie Fingerprinter/Miner.
            .antiTracking(
                if (strict) ContentBlocking.AntiTracking.STRICT
                else ContentBlocking.AntiTracking.DEFAULT or ContentBlocking.AntiTracking.FINGERPRINTING or
                    ContentBlocking.AntiTracking.CRYPTOMINING or ContentBlocking.AntiTracking.STP
            )
            .enhancedTrackingProtectionLevel(if (strict) ContentBlocking.EtpLevel.STRICT else ContentBlocking.EtpLevel.DEFAULT)
            .strictSocialTrackingProtection(strict)
            // Vollständiger Cookie-Schutz: Cookies von Drittseiten werden pro Website isoliert.
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookiePurging(true)
            // Schutz vor Phishing- und Schadsoftware-Seiten.
            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
            // Tracking-Parameter (z. B. fbclid) aus Links entfernen.
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .build()

        val builder = GeckoRuntimeSettings.Builder()
            .configFilePath("") // nie eine Debug-Konfigurationsdatei von außen einlesen
            .aboutConfigEnabled(false)
            .remoteDebuggingEnabled(false)
            .consoleOutput(false) // keine Webseiten-Konsolenausgaben ins Systemlog (kostet Zeit)
            .contentBlocking(contentBlocking)
            .allowInsecureConnections(
                if (prefs.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL
            )
            .enterpriseRootsEnabled(false) // nur Mozillas Zertifikatsstellen, keine nutzerinstallierten
            .loginAutofillEnabled(false)
            .globalPrivacyControlEnabled(true)
            .extensionsProcessEnabled(true) // Erweiterungen in eigenem Prozess
            .extensionsWebAPIEnabled(false)
            .isolatedProcessEnabled(prefs.isolatedProcess)
            .fissionEnabled(prefs.siteIsolation)
            .translationsOfferPopup(false)
            .lowMemoryDetection(true)
            .javaScriptEnabled(prefs.javaScript)
            .webFontsEnabled(prefs.webFonts)
            // Zoom überall erzwingen, Doppeltipp-Zoom, kein ungefragtes Reinzoomen bei Eingabefeldern.
            .forceUserScalableEnabled(true)
            .doubleTapZoomingEnabled(prefs.doubleTapZoom)
            .inputAutoZoomEnabled(false)
            .fontInflation(prefs.fontInflation)
            .preferredColorScheme(
                if (prefs.darkPages) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
            )

        if (prefs.fontScale > 0) {
            builder.automaticFontSizeAdjustment(false)
            builder.fontSizeFactor(prefs.fontScale / 100f)
        } else {
            builder.automaticFontSizeAdjustment(true)
        }

        // Optionale Seitenbreite: rendert Seiten mit z. B. 360 CSS-Pixeln statt der sehr schmalen Uhr-Breite.
        if (prefs.pageWidth > 0) {
            // Tatsächliche Breite der Webseite (abzüglich Rand auf runden Displays).
            val insetH = Ui.webInsetFractions(app, prefs.roundInset).first
            val widthPx = app.resources.displayMetrics.widthPixels * (1f - 2f * insetH)
            val density = widthPx / prefs.pageWidth
            if (density in 0.5f..4f) builder.displayDensityOverride(density)
        }

        val runtime = GeckoRuntime.create(app, builder.build())
        runtime.settings.setFingerprintingProtection(prefs.fingerprintProtection)
        runtime.settings.setFingerprintingProtectionPrivateBrowsing(true)
        runtime.setDelegate(object : GeckoRuntime.Delegate {
            override fun onShutdown() {
                // Gecko hat sich beendet (z. B. schwerer Fehler) – Prozess beenden, beim nächsten Öffnen frisch starten.
                Process.killProcess(Process.myPid())
            }
        })
        instance = runtime

        Extensions.init(app, runtime)
        return runtime
    }

    /** Übernimmt Einstellungen, die ohne Neustart geändert werden können. */
    @MainThread
    fun applyLiveSettings(context: Context) {
        val runtime = instance ?: return
        val prefs = Prefs(context)
        val s = runtime.settings
        s.setJavaScriptEnabled(prefs.javaScript)
        s.setWebFontsEnabled(prefs.webFonts)
        s.setFontInflationEnabled(prefs.fontInflation)
        s.setDoubleTapZoomingEnabled(prefs.doubleTapZoom)
        s.setPreferredColorScheme(
            if (prefs.darkPages) GeckoRuntimeSettings.COLOR_SCHEME_DARK else GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM
        )
        s.setAllowInsecureConnections(
            if (prefs.httpsOnly) GeckoRuntimeSettings.HTTPS_ONLY else GeckoRuntimeSettings.ALLOW_ALL
        )
        s.setFingerprintingProtection(prefs.fingerprintProtection)
        if (prefs.fontScale > 0) {
            s.setAutomaticFontSizeAdjustment(false)
            s.setFontSizeFactor(prefs.fontScale / 100f)
        } else {
            s.setAutomaticFontSizeAdjustment(true)
        }
    }

    val isStarted: Boolean get() = instance != null
}
