package de.wearinternet.browser

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import androidx.annotation.MainThread
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.MediaSession
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.concurrent.Executors

/**
 * Der eine Browser-Tab der App. Lebt unabhängig von der Activity, damit Seiten bei
 * Konfigurationswechseln nicht neu laden. Für Akku und Speicher gibt es bewusst nur einen Tab.
 */
object MainTab {
    interface Listener {
        fun onStateChanged()
        fun onFullScreenChanged(fullScreen: Boolean)
        fun onScrolled()
        fun onContextMenu(element: GeckoSession.ContentDelegate.ContextElement)
        fun onSessionReplaced()
    }

    var session: GeckoSession? = null
        private set
    var listener: Listener? = null

    var url: String = ""
        private set
    var title: String = ""
        private set
    var canGoBack = false
        private set
    var canGoForward = false
        private set
    var progress = 100
        private set
    var loading = false
        private set
    var secure = false
        private set
    var fullScreen = false
        private set

    private var lastState: GeckoSession.SessionState? = null
    private var mediaSession: MediaSession? = null
    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var crashTimes = ArrayList<Long>()
    private val suspendRunnable = Runnable { suspendSession() }

    /** true, wenn beim letzten Öffnen ein gespeicherter Seitenzustand wiederhergestellt wurde. */
    var restored = false
        private set

    val isPrivate: Boolean get() = session?.settings?.usePrivateMode == true
    val isDesktopMode: Boolean
        get() = session?.settings?.userAgentMode == GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
    val hasPage: Boolean get() = UrlUtils.isWebUrl(url) || UrlUtils.scheme(url) == "moz-extension"

    @MainThread
    fun ensureOpen(context: Context): GeckoSession {
        appContext = context.applicationContext
        session?.let { if (it.isOpen) return it }
        val runtime = Gecko.runtime(appContext)
        val prefs = Prefs(appContext)
        val desktop = prefs.desktopMode
        val s = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(prefs.privateMode)
                .useTrackingProtection(true)
                .suspendMediaWhenInactive(true)
                .userAgentMode(if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build()
        )
        s.setNavigationDelegate(navigation)
        s.setProgressDelegate(progressDelegate)
        s.setContentDelegate(content)
        s.setPromptDelegate(Prompts)
        s.setPermissionDelegate(DenyPermissions)
        s.setScrollDelegate(scroll)
        s.setMediaSessionDelegate(media)
        s.open(runtime)
        session = s
        Extensions.attachToSession(s)
        runtime.webExtensionController.setTabActive(s, true)

        val state = lastState ?: if (prefs.privateMode) null else readState()
        restored = state != null
        if (state != null) s.restoreState(state)
        return s
    }

    @MainThread
    fun load(context: Context, url: String) {
        ensureOpen(context).loadUri(url)
    }

    /** Holt die Browser-Activity nach vorn (z. B. wenn eine Erweiterung einen Link öffnet). */
    fun bringToFront(context: Context) {
        val intent = Intent(context, BrowserActivity::class.java)
            .setAction(BrowserActivity.ACTION_SHOW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        context.startActivity(intent)
    }

    fun setDesktopMode(enabled: Boolean) {
        val s = session ?: return
        s.settings.setUserAgentMode(
            if (enabled) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        s.settings.setViewportMode(
            if (enabled) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
        s.reload()
    }

    fun pauseMedia() {
        try {
            mediaSession?.pause()
        } catch (_: Exception) {
        }
    }

    /** Nach [delayMs] im Hintergrund wird die Seite geschlossen (Akku/Speicher). */
    fun scheduleSuspend(delayMs: Long) {
        main.removeCallbacks(suspendRunnable)
        if (delayMs > 0) main.postDelayed(suspendRunnable, delayMs)
    }

    fun cancelSuspend() {
        main.removeCallbacks(suspendRunnable)
    }

    /** Schließt die Seite komplett (gibt Speicher und Akku frei); der Zustand wird vorher gesichert. */
    @MainThread
    fun suspendSession() {
        val s = session ?: return
        persistState()
        mediaSession = null
        try {
            s.close()
        } catch (_: Exception) {
        }
        session = null
        listener?.onSessionReplaced()
    }

    /** Neuer Tab mit aktuellen Einstellungen (z. B. nach Umschalten des privaten Modus). */
    @MainThread
    fun recreate(context: Context) {
        val currentUrl = url
        session?.let {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        session = null
        lastState = null
        deleteState()
        resetPageInfo()
        val s = ensureOpen(context)
        if (UrlUtils.isWebUrl(currentUrl)) s.loadUri(currentUrl)
        listener?.onSessionReplaced()
    }

    /** Nach "Browserdaten löschen": Tab neu, ohne alten Verlauf. */
    @MainThread
    fun reset(context: Context) {
        session?.let {
            try {
                it.purgeHistory()
                it.close()
            } catch (_: Exception) {
            }
        }
        session = null
        lastState = null
        deleteState()
        resetPageInfo()
        ensureOpen(context)
        listener?.onSessionReplaced()
    }

    private fun resetPageInfo() {
        url = ""
        title = ""
        canGoBack = false
        canGoForward = false
        loading = false
        progress = 100
        fullScreen = false
    }

    // ---------------- Sitzungszustand sichern/wiederherstellen ----------------

    private fun stateFile() = AtomicFile(File(appContext.filesDir, "session_state.json"))

    fun persistState() {
        if (!::appContext.isInitialized) return
        if (isPrivate || Prefs(appContext).privateMode) {
            deleteState()
            return
        }
        val text = lastState?.toString() ?: return
        val file = stateFile()
        io.execute {
            val out = try {
                file.startWrite()
            } catch (_: Exception) {
                return@execute
            }
            try {
                out.write(text.toByteArray(Charsets.UTF_8))
                file.finishWrite(out)
            } catch (_: Exception) {
                file.failWrite(out)
            }
        }
    }

    private fun readState(): GeckoSession.SessionState? = try {
        GeckoSession.SessionState.fromString(String(stateFile().readFully(), Charsets.UTF_8))
    } catch (_: Exception) {
        null
    }

    fun deleteState() {
        if (!::appContext.isInitialized) return
        val file = stateFile()
        io.execute { file.delete() }
    }

    private fun notifyChanged() {
        listener?.onStateChanged()
    }

    // ---------------- Delegates ----------------

    private val navigation = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            MainTab.url = url ?: ""
            notifyChanged()
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            MainTab.canGoBack = canGoBack
            notifyChanged()
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            MainTab.canGoForward = canGoForward
            notifyChanged()
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? = WebPolicy.check(appContext, request)

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            // Neue Fenster (target=_blank, window.open) öffnen im selben Tab.
            if (UrlUtils.isWebUrl(uri)) main.post { session.loadUri(uri) }
            return null
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? =
            GeckoResult.fromValue(ErrorPages.create(uri, error))
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            loading = true
            progress = 5
            notifyChanged()
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            loading = false
            progress = 100
            notifyChanged()
            if (success) recordHistory()
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            MainTab.progress = progress
            notifyChanged()
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
        ) {
            secure = securityInfo.isSecure
            notifyChanged()
        }

        override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
            lastState = sessionState
        }
    }

    private val content = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            MainTab.title = title ?: ""
            notifyChanged()
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            MainTab.fullScreen = fullScreen
            listener?.onFullScreenChanged(fullScreen)
        }

        override fun onContextMenu(
            session: GeckoSession,
            screenX: Int,
            screenY: Int,
            element: GeckoSession.ContentDelegate.ContextElement,
        ) {
            listener?.onContextMenu(element)
        }

        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            Downloads.handle(appContext, response)
        }

        override fun onCrash(session: GeckoSession) {
            main.post { recover(session) }
        }

        override fun onKill(session: GeckoSession) {
            main.post { recover(session) }
        }
    }

    private val scroll = object : GeckoSession.ScrollDelegate {
        override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
            listener?.onScrolled()
        }
    }

    private val media = object : MediaSession.Delegate {
        override fun onActivated(session: GeckoSession, mediaSession: MediaSession) {
            MainTab.mediaSession = mediaSession
        }

        override fun onDeactivated(session: GeckoSession, mediaSession: MediaSession) {
            if (MainTab.mediaSession === mediaSession) MainTab.mediaSession = null
        }
    }

    /** Inhaltsprozess abgestürzt oder vom System beendet → Tab neu aufbauen und Zustand wiederherstellen. */
    private fun recover(crashed: GeckoSession) {
        if (crashed !== session) return
        val now = SystemClock.elapsedRealtime()
        crashTimes.removeAll { now - it > 60_000 }
        crashTimes.add(now)
        val crashLoop = crashTimes.size >= 3
        try {
            crashed.close()
        } catch (_: Exception) {
        }
        session = null
        mediaSession = null
        if (crashLoop) {
            // Seite stürzt immer wieder ab → nicht erneut laden.
            lastState = null
            deleteState()
            resetPageInfo()
        }
        val s = ensureOpen(appContext)
        if (!crashLoop && lastState == null && UrlUtils.isWebUrl(url)) s.loadUri(url)
        listener?.onSessionReplaced()
        Ui.toast(appContext, if (crashLoop) "Seite stürzt wiederholt ab und wurde geschlossen" else "Seite wurde neu geladen")
    }

    private fun recordHistory() {
        val s = session ?: return
        if (s.settings.usePrivateMode || !Prefs(appContext).saveHistory) return
        if (!UrlUtils.isWebUrl(url)) return
        Store.history(appContext).addTop(url, title.ifBlank { UrlUtils.host(url) })
    }
}
