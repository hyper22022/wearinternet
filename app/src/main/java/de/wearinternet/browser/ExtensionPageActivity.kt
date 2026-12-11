package de.wearinternet.browser

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import kotlin.math.roundToInt

/** Sitzungen für Erweiterungsseiten (Popups, Optionsseiten, von Erweiterungen geöffnete Tabs). */
object PageSessions {
    class Entry(val session: GeckoSession, val title: String, val kind: Int, val extensionId: String) {
        var closeRequested: (() -> Unit)? = null
        var canGoBack = false
    }

    private val entries = HashMap<Int, Entry>()
    private var nextId = 1

    fun put(session: GeckoSession, title: String, kind: Int, extensionId: String): Int {
        val id = nextId++
        entries[id] = Entry(session, title, kind, extensionId)
        return id
    }

    fun get(id: Int): Entry? = entries[id]

    fun findId(session: GeckoSession): Int? = entries.entries.firstOrNull { it.value.session === session }?.key

    /** Schließt die Seite (Activity beendet sich, Sitzung wird geschlossen). */
    fun requestClose(id: Int) {
        val e = entries[id] ?: return
        val close = e.closeRequested
        if (close != null) {
            close()
        } else {
            remove(id)
        }
    }

    fun remove(id: Int) {
        val e = entries.remove(id) ?: return
        try {
            if (e.session.isOpen) e.session.close()
        } catch (_: Exception) {
        }
    }
}

/** Zeigt eine Erweiterungsseite (z. B. das uBlock-Origin-Popup) als eigene Vollbild-Ansicht. */
class ExtensionPageActivity : BaseActivity() {
    companion object {
        const val EXTRA_ID = "page_id"
        const val KIND_POPUP = 1
        const val KIND_TAB = 2

        /** Desktop-Breite (980 px, per Zwei-Finger-Zoom erreichbar). */
        const val DESKTOP = -1

        /** Wählbare Breiten in CSS-Pixeln: 0 = Breite der Uhr, danach immer breiter (Inhalt kleiner). */
        private val WIDTHS = intArrayOf(0, 320, 400, 480, DESKTOP)

        /**
         * Breite für die Seite einer Erweiterung. Popups sind meist fest für ~350–400 px gebaut
         * (z. B. Bitwarden) – sie starten deshalb mit 400 px; uBlock Origin passt sich selbst an.
         */
        fun widthFor(context: Context, extensionId: String, kind: Int): Int {
            val prefs = Prefs(context)
            prefs.extensionPageWidth(extensionId)?.let { if (it in WIDTHS) return it }
            if (prefs.extensionPageWide(extensionId)) return 400 // frühere Einstellung "Ganze Seite"
            return if (kind == KIND_POPUP && extensionId != Extensions.UBLOCK_ID) 400 else 0
        }
    }

    private var pageId = 0
    private var entry: PageSessions.Entry? = null
    private lateinit var geckoView: PanGeckoView
    private lateinit var edgePan: EdgePanLayout
    private var widthIndex = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pageId = intent.getIntExtra(EXTRA_ID, 0)
        val e = PageSessions.get(pageId)
        if (e == null || !e.session.isOpen) {
            finish()
            return
        }
        entry = e
        e.closeRequested = { finish() }

        val session = e.session
        session.setPromptDelegate(Prompts)
        session.setPermissionDelegate(DenyPermissions)
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                e.canGoBack = canGoBack
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny>? {
                // Web-Links aus Erweiterungsseiten öffnen im Browser-Tab statt hier.
                if (UrlUtils.isWebUrl(request.uri) && request.hasUserGesture && !request.isRedirect &&
                    !UrlUtils.isXpi(request.uri)
                ) {
                    MainTab.openInNewTab(this@ExtensionPageActivity, request.uri, fromCurrent = true)
                    MainTab.bringToFront(this@ExtensionPageActivity)
                    finish()
                    return GeckoResult.deny()
                }
                return WebPolicy.check(this@ExtensionPageActivity, request)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (UrlUtils.isWebUrl(uri)) {
                    MainTab.openInNewTab(this@ExtensionPageActivity, uri, fromCurrent = true)
                    MainTab.bringToFront(this@ExtensionPageActivity)
                    finish()
                }
                return null
            }

            override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? =
                GeckoResult.fromValue(ErrorPages.create(uri, error))
        })
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onCloseRequest(session: GeckoSession) {
                finish()
            }

            override fun onCrash(session: GeckoSession) {
                finish()
            }

            override fun onKill(session: GeckoSession) {
                finish()
            }

            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                Downloads.handle(this@ExtensionPageActivity, response)
            }
        })

        geckoView = PanGeckoView(this).apply {
            setAutofillEnabled(false)
            setSession(session)
            coverUntilFirstPaint(Color.BLACK)
        }
        val prefs = Prefs(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        edgePan = EdgePanLayout(this).apply {
            attach(geckoView)
            panEnabled = prefs.edgePan && prefs.roundInset != Ui.INSET_FULLY_VISIBLE
        }
        root.addView(edgePan, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        widthIndex = WIDTHS.indexOf(widthFor(this, e.extensionId, e.kind)).coerceAtLeast(0)
        applyWidth()

        // Unten: Inhalt kleiner (−, Seite breiter) / Schließen / Inhalt größer (+).
        val smaller = Ui.roundButton(this, "−", "Kleiner (mehr Platz)") { changeWidth(+1) }
        val close = Ui.roundButton(this, "✕", "Schließen") { finish() }
        val bigger = Ui.roundButton(this, "+", "Größer") { changeWidth(-1) }
        val size = Ui.dp(this, 34f)
        listOf(smaller, close, bigger).forEach {
            it.alpha = 0.75f
            it.textSize = 15f
            it.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = Ui.dp(this@ExtensionPageActivity, 3f)
                marginEnd = Ui.dp(this@ExtensionPageActivity, 3f)
            }
        }
        val buttons = Ui.row(this, smaller, close, bigger)
        root.addView(buttons, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = Ui.dp(this@ExtensionPageActivity, 4f)
        })
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val current = entry
                if (current != null && current.canGoBack) current.session.goBack() else finish()
            }
        })
    }

    private fun changeWidth(step: Int) {
        val e = entry ?: return
        val next = (widthIndex + step).coerceIn(0, WIDTHS.lastIndex)
        if (next == widthIndex) {
            Ui.toast(this, if (step > 0) "Kleiner geht es nicht" else "Größer geht es nicht")
            return
        }
        widthIndex = next
        Prefs(this).setExtensionPageWidth(e.extensionId, WIDTHS[next])
        applyWidth()
        Ui.toast(
            this,
            when (val css = WIDTHS[next]) {
                0 -> "An die Uhr angepasst"
                DESKTOP -> "Desktop-Breite – mit zwei Fingern zoomen"
                else -> "Breite $css px"
            },
        )
    }

    /**
     * Rendert die Seite in der gewählten CSS-Breite und verkleinert die Ansicht passend, statt sie
     * abzuschneiden. Beispiel: 400 px auf einer ~240 px breiten Uhr → Ansicht 1,7× so groß gerechnet
     * und mit 0,6 dargestellt. Bild und Touch-Koordinaten rechnet Android dabei selbst um.
     */
    private fun applyWidth() {
        val e = entry ?: return
        val css = WIDTHS[widthIndex]
        val mode = if (css == DESKTOP) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        if (e.session.settings.viewportMode != mode) {
            e.session.settings.setViewportMode(mode)
            e.session.reload()
        }
        val prefs = Prefs(this)
        val dm = resources.displayMetrics
        val (fh, fv) = Ui.webInsetFractions(this, prefs.roundInset)
        val h = (dm.widthPixels * fh).roundToInt()
        val v = (dm.heightPixels * fv).roundToInt()
        val availW = dm.widthPixels - 2 * h
        val availH = dm.heightPixels - 2 * v
        // Pixel pro CSS-Pixel wie in Gecko (inkl. optionaler fester Seitenbreite aus den Einstellungen).
        val override = if (prefs.pageWidth > 0) dm.widthPixels * (1f - 2f * fh) / prefs.pageWidth else 0f
        val density = if (override in 0.5f..4f) override else dm.density
        val cssNow = availW / density
        val scale = if (css > 0 && css > cssNow) cssNow / css else 1f
        val lp = geckoView.layoutParams as FrameLayout.LayoutParams
        lp.width = (availW / scale).roundToInt()
        lp.height = (availH / scale).roundToInt()
        lp.gravity = Gravity.TOP or Gravity.START
        lp.setMargins(h, v, 0, 0)
        geckoView.layoutParams = lp
        geckoView.pivotX = 0f
        geckoView.pivotY = 0f
        geckoView.scaleX = scale
        geckoView.scaleY = scale
        edgePan.reset(animate = false)
    }

    override fun onStart() {
        super.onStart()
        entry?.session?.setActive(true)
    }

    override fun onStop() {
        entry?.session?.setActive(false)
        super.onStop()
    }

    override fun onRotary(delta: Float): Boolean {
        val session = entry?.session ?: return false
        if (!::geckoView.isInitialized) return false
        scrollWebPage(geckoView, session, delta, horizontal = false)
        return true
    }

    override fun onDestroy() {
        entry?.closeRequested = null
        if (entry != null) {
            if (::geckoView.isInitialized) geckoView.releaseSession()
            if (isFinishing) PageSessions.remove(pageId)
        }
        super.onDestroy()
    }
}
