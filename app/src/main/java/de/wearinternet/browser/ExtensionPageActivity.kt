package de.wearinternet.browser

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/** Sitzungen für Erweiterungsseiten (Popups, Optionsseiten, von Erweiterungen geöffnete Tabs). */
object PageSessions {
    class Entry(val session: GeckoSession, val title: String, val kind: Int) {
        var closeRequested: (() -> Unit)? = null
        var canGoBack = false
    }

    private val entries = HashMap<Int, Entry>()
    private var nextId = 1

    fun put(session: GeckoSession, title: String, kind: Int): Int {
        val id = nextId++
        entries[id] = Entry(session, title, kind)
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
    }

    private var pageId = 0
    private var entry: PageSessions.Entry? = null
    private lateinit var geckoView: GeckoView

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
                    MainTab.load(this@ExtensionPageActivity, request.uri)
                    MainTab.bringToFront(this@ExtensionPageActivity)
                    finish()
                    return GeckoResult.deny()
                }
                return WebPolicy.check(this@ExtensionPageActivity, request)
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (UrlUtils.isWebUrl(uri)) {
                    MainTab.load(this@ExtensionPageActivity, uri)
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

        geckoView = GeckoView(this).apply {
            setAutofillEnabled(false)
            setSession(session)
            coverUntilFirstPaint(Color.BLACK)
        }
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(geckoView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Ui.applyWebInsets(geckoView, Prefs(this).roundInset)
        val close = Ui.roundButton(this, "✕", "Schließen") { finish() }.apply { alpha = 0.75f }
        root.addView(close, FrameLayout.LayoutParams(Ui.dp(this, 36f), Ui.dp(this, 36f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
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
        val f = (delta * Prefs(this).rotaryFraction()).coerceIn(-0.9, 0.9)
        session.panZoomController.scrollBy(ScreenLength.zero(), ScreenLength.fromVisualViewportHeight(f), PanZoomController.SCROLL_BEHAVIOR_SMOOTH)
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
