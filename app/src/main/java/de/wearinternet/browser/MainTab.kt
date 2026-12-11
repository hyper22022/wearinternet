package de.wearinternet.browser

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AtomicFile
import androidx.annotation.MainThread
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.util.concurrent.Executors

/** Ein Tab. Nur der aktive hat eine offene Gecko-Sitzung, die anderen liegen als gespeicherter Zustand bereit. */
class TabInfo(val id: Long, var url: String, var title: String, var parentId: Long) {
    /** Letzter bekannter Seitenzustand (Verlauf, Scrollposition, Formulare). */
    var state: GeckoSession.SessionState? = null
    var stateChecked = false

    val label: String get() = title.ifBlank { if (UrlUtils.isWebUrl(url)) UrlUtils.host(url) else "Neuer Tab" }
}

/**
 * Die Tabs der App und der gerade sichtbare Tab. Lebt unabhängig von der Activity, damit Seiten
 * bei Konfigurationswechseln nicht neu laden.
 *
 * Für Akku und Speicher ist immer nur **ein** Tab geöffnet: Beim Wechseln wird der Zustand des
 * bisherigen gesichert und seine Sitzung geschlossen; der neue Tab wird aus seinem Zustand
 * wiederhergestellt (meist aus dem Cache, also schnell). Hintergrund-Tabs kosten so nichts.
 */
object MainTab {
    interface Listener {
        fun onStateChanged()
        fun onFullScreenChanged(fullScreen: Boolean)
        fun onContextMenu(element: GeckoSession.ContentDelegate.ContextElement)
        fun onSessionReplaced()
        /** Die sichtbare Sitzung wird gleich geschlossen (Ansicht davon lösen). */
        fun onSessionClosing() {}
    }

    private const val MAX_TABS = 50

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

    private lateinit var appContext: Context
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var crashTimes = ArrayList<Long>()
    private val suspendRunnable = Runnable { suspendSession() }

    // ---------------- Tabs ----------------

    private val tabList = ArrayList<TabInfo>()
    private var activeId = 0L
    private var nextId = 1L
    private var tabsLoaded = false

    val tabs: List<TabInfo> get() = tabList
    val tabCount: Int get() = tabList.size
    val activeTab: TabInfo?
        get() = tabList.firstOrNull { it.id == activeId }

    /** true, wenn beim letzten Öffnen ein gespeicherter Seitenzustand wiederhergestellt wurde. */
    var restored = false
        private set

    val isPrivate: Boolean get() = session?.settings?.usePrivateMode == true
    val isDesktopMode: Boolean
        get() = session?.settings?.userAgentMode == GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
    val hasPage: Boolean get() = UrlUtils.isWebUrl(url) || UrlUtils.scheme(url) == "moz-extension"

    /** Tab wurde aus einem anderen Tab heraus geöffnet → "Zurück" auf der ersten Seite schließt ihn. */
    val canCloseToParent: Boolean
        get() = activeTab?.parentId?.let { p -> p != 0L && tabList.any { it.id == p } } ?: false

    @MainThread
    fun ensureOpen(context: Context): GeckoSession {
        appContext = context.applicationContext
        loadTabs()
        session?.let { if (it.isOpen) return it }
        val runtime = Gecko.runtime(appContext)
        val prefs = Prefs(appContext)
        val desktop = prefs.desktopMode
        val s = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(prefs.privateMode)
                .useTrackingProtection(true)
                .suspendMediaWhenInactive(true) // Medien pausieren automatisch, sobald der Tab inaktiv ist
                .userAgentMode(if (desktop) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(if (desktop) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build()
        )
        s.setNavigationDelegate(navigation)
        s.setProgressDelegate(progressDelegate)
        s.setContentDelegate(content)
        s.setPromptDelegate(Prompts)
        s.setPermissionDelegate(DenyPermissions)
        KeyboardGate.install(appContext, s)
        s.open(runtime)
        session = s
        runtime.webExtensionController.setTabActive(s, true)

        val tab = activeTab ?: addTab("", 0L).also { activeId = it.id }
        url = tab.url
        title = tab.title
        val state = stateOf(tab, prefs)
        restored = state != null
        when {
            state != null -> s.restoreState(state)
            UrlUtils.isWebUrl(tab.url) -> s.loadUri(tab.url)
        }
        return s
    }

    @MainThread
    fun load(context: Context, url: String) {
        val s = ensureOpen(context)
        // Bis Gecko die Adresse meldet, gilt die angeforderte (kein Menü über einer ladenden Seite).
        if (!hasPage) {
            MainTab.url = url
            activeTab?.url = url
        }
        s.loadUri(url)
    }

    /**
     * Öffnet [url] in einem neuen Tab (z. B. Links aus anderen Apps oder target=_blank).
     * Ist der aktuelle Tab noch leer, wird stattdessen er benutzt.
     */
    @MainThread
    fun openInNewTab(context: Context, url: String, fromCurrent: Boolean) {
        appContext = context.applicationContext
        loadTabs()
        if (!hasPage && activeTab != null && session != null) {
            load(context, url)
            return
        }
        newTab(context, url, parentId = if (fromCurrent) activeId else 0L)
    }

    /** Neuer Tab mit [url] (oder leer → Menü) und sofort anzeigen. */
    @MainThread
    fun newTab(context: Context, url: String?, parentId: Long = 0L) {
        appContext = context.applicationContext
        loadTabs()
        deactivateCurrent()
        val currentIndex = tabList.indexOfFirst { it.id == activeId }
        val tab = addTab(url.orEmpty(), parentId, insertAt = if (currentIndex >= 0) currentIndex + 1 else tabList.size)
        activeId = tab.id
        trimTabs()
        resetPageInfo()
        ensureOpen(appContext)
        persistIndex()
        listener?.onSessionReplaced()
    }

    @MainThread
    fun switchTo(context: Context, id: Long) {
        appContext = context.applicationContext
        loadTabs()
        if (id == activeId && session != null) return
        if (tabList.none { it.id == id }) return
        deactivateCurrent()
        activeId = id
        resetPageInfo()
        ensureOpen(appContext)
        persistIndex()
        listener?.onSessionReplaced()
    }

    /** Schließt einen Tab. War es der sichtbare, geht es zum Ursprungs- bzw. Nachbar-Tab. */
    @MainThread
    fun closeTab(context: Context, id: Long) {
        appContext = context.applicationContext
        loadTabs()
        val index = tabList.indexOfFirst { it.id == id }
        if (index < 0) return
        val tab = tabList.removeAt(index)
        deleteTabState(tab.id)
        tabList.forEach { if (it.parentId == tab.id) it.parentId = tab.parentId }
        if (id == activeId) {
            closeSession()
            val next = tabList.firstOrNull { it.id == tab.parentId }
                ?: tabList.getOrNull(index)
                ?: tabList.getOrNull(index - 1)
                ?: addTab("", 0L)
            activeId = next.id
            resetPageInfo()
            ensureOpen(appContext)
            listener?.onSessionReplaced()
        }
        persistIndex()
    }

    /** Alle Tabs schließen, ein leerer bleibt. */
    @MainThread
    fun closeAllTabs(context: Context) {
        appContext = context.applicationContext
        loadTabs()
        closeSession()
        tabList.forEach { deleteTabState(it.id) }
        tabList.clear()
        activeId = addTab("", 0L).id
        resetPageInfo()
        ensureOpen(appContext)
        persistIndex()
        listener?.onSessionReplaced()
    }

    private fun addTab(url: String, parentId: Long, insertAt: Int = tabList.size): TabInfo {
        val tab = TabInfo(nextId++, url, "", parentId).apply { stateChecked = true }
        tabList.add(insertAt.coerceIn(0, tabList.size), tab)
        return tab
    }

    /** Zu viele Tabs → die ältesten (nicht den sichtbaren) schließen. */
    private fun trimTabs() {
        while (tabList.size > MAX_TABS) {
            val victim = tabList.firstOrNull { it.id != activeId } ?: return
            tabList.remove(victim)
            deleteTabState(victim.id)
        }
    }

    /** Zustand des sichtbaren Tabs sichern und seine Sitzung schließen. */
    private fun deactivateCurrent() {
        val s = session ?: return
        activeTab?.let { tab ->
            tab.url = url.ifEmpty { tab.url }
            tab.title = title.ifEmpty { tab.title }
            writeTabState(tab)
        }
        closeSession(s)
    }

    private fun closeSession(s: GeckoSession? = session) {
        if (s == null) return
        if (s === session) {
            listener?.onSessionClosing()
            session = null
        }
        try {
            s.close()
        } catch (_: Exception) {
        }
    }

    // ---------------- Bestehende Funktionen ----------------

    /** Holt die Browser-Activity nach vorn (z. B. wenn eine Erweiterung einen Link öffnet). */
    fun bringToFront(context: Context) {
        val intent = Intent(context, BrowserActivity::class.java)
            .setAction(BrowserActivity.ACTION_SHOW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        context.startActivity(intent)
    }

    /** Desktop-Ansicht für den Tab umschalten (lädt die Seite neu, wenn sich etwas ändert). */
    fun setDesktopMode(enabled: Boolean) {
        val s = session ?: return
        if (isDesktopMode == enabled) return
        s.settings.setUserAgentMode(
            if (enabled) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP else GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        )
        s.settings.setViewportMode(
            if (enabled) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        )
        s.reload()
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
        closeSession(s)
        listener?.onSessionReplaced()
    }

    /** Sichtbaren Tab mit aktuellen Einstellungen neu aufbauen (z. B. nach Umschalten des privaten Modus). */
    @MainThread
    fun recreate(context: Context) {
        appContext = context.applicationContext
        loadTabs()
        val currentUrl = url
        closeSession()
        activeTab?.let {
            it.state = null
            it.url = currentUrl
            deleteTabState(it.id)
        }
        resetPageInfo()
        ensureOpen(context)
        persistIndex()
        listener?.onSessionReplaced()
    }

    /** Nach "Browserdaten löschen": alle Tabs und ihr Verlauf weg, ein leerer Tab bleibt. */
    @MainThread
    fun reset(context: Context) {
        appContext = context.applicationContext
        loadTabs()
        session?.let {
            try {
                it.purgeHistory()
            } catch (_: Exception) {
            }
        }
        closeAllTabs(context)
    }

    private fun resetPageInfo() {
        val tab = activeTab
        url = tab?.url.orEmpty()
        title = tab?.title.orEmpty()
        canGoBack = false
        canGoForward = false
        loading = false
        progress = 100
        secure = false
        fullScreen = false
    }

    // ---------------- Speichern / Wiederherstellen ----------------

    private fun indexFile() = AtomicFile(File(appContext.filesDir, "tabs.json"))
    private fun stateFile(id: Long) = AtomicFile(File(appContext.filesDir, "tab_$id.state"))
    private fun legacyStateFile() = File(appContext.filesDir, "session_state.json")

    private fun savingAllowed(): Boolean = !(isPrivate || Prefs(appContext).privateMode)

    /** Liest die Tab-Liste einmal pro Prozess (klein, darum direkt). */
    private fun loadTabs() {
        if (tabsLoaded) return
        tabsLoaded = true
        if (!savingAllowed()) return
        try {
            val json = JSONObject(String(indexFile().readFully(), Charsets.UTF_8))
            val arr = json.getJSONArray("tabs")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val tab = TabInfo(o.getLong("id"), o.optString("url"), o.optString("title"), o.optLong("parent"))
                tabList.add(tab)
                if (tab.id >= nextId) nextId = tab.id + 1
            }
            activeId = json.optLong("active", tabList.firstOrNull()?.id ?: 0L)
            if (tabList.none { it.id == activeId }) activeId = tabList.firstOrNull()?.id ?: 0L
        } catch (_: Exception) {
            // Noch keine Tab-Liste: frühere Version mit nur einem Tab übernehmen.
            val legacy = legacyStateFile()
            if (legacy.isFile) {
                val tab = addTab("", 0L)
                activeId = tab.id
                try {
                    tab.state = GeckoSession.SessionState.fromString(legacy.readText(Charsets.UTF_8))
                } catch (_: Exception) {
                }
                legacy.delete()
            }
        }
    }

    private fun stateOf(tab: TabInfo, prefs: Prefs): GeckoSession.SessionState? {
        tab.state?.let { return it }
        if (tab.stateChecked || prefs.privateMode) return null
        tab.stateChecked = true
        tab.state = try {
            GeckoSession.SessionState.fromString(String(stateFile(tab.id).readFully(), Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
        return tab.state
    }

    /** Sichtbaren Tab und Tab-Liste sichern (z. B. wenn die App in den Hintergrund geht). */
    fun persistState() {
        if (!::appContext.isInitialized) return
        if (!savingAllowed()) {
            deleteAllFiles()
            return
        }
        activeTab?.let { tab ->
            if (url.isNotEmpty()) tab.url = url
            if (title.isNotEmpty()) tab.title = title
            writeTabState(tab)
        }
        persistIndex()
    }

    private fun persistIndex() {
        if (!::appContext.isInitialized || !savingAllowed()) return
        val arr = JSONArray()
        tabList.forEach {
            arr.put(JSONObject().put("id", it.id).put("url", it.url).put("title", it.title.take(300)).put("parent", it.parentId))
        }
        val text = JSONObject().put("active", activeId).put("tabs", arr).toString()
        writeAsync(indexFile(), text)
    }

    private fun writeTabState(tab: TabInfo) {
        if (!savingAllowed()) return
        val text = tab.state?.toString() ?: return
        writeAsync(stateFile(tab.id), text)
    }

    private fun writeAsync(file: AtomicFile, text: String) {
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

    private fun deleteTabState(id: Long) {
        if (!::appContext.isInitialized) return
        val file = stateFile(id)
        io.execute { file.delete() }
    }

    private fun deleteAllFiles() {
        val dir = appContext.filesDir
        io.execute {
            dir.listFiles()?.forEach { f ->
                if (f.name == "tabs.json" || (f.name.startsWith("tab_") && f.name.endsWith(".state"))) f.delete()
            }
            File(dir, "session_state.json").delete()
        }
    }

    private fun notifyChanged() {
        listener?.onStateChanged()
    }

    // ---------------- Delegates (nur für die sichtbare Sitzung) ----------------

    private val navigation = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            if (session !== MainTab.session) return
            MainTab.url = url ?: ""
            if (UrlUtils.isWebUrl(MainTab.url)) activeTab?.url = MainTab.url
            notifyChanged()
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            if (session !== MainTab.session) return
            MainTab.canGoBack = canGoBack
            notifyChanged()
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            if (session !== MainTab.session) return
            MainTab.canGoForward = canGoForward
            notifyChanged()
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny>? = WebPolicy.check(appContext, request)

        override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
            // Neue Fenster (target=_blank, window.open) öffnen in einem neuen Tab.
            if (UrlUtils.isWebUrl(uri)) main.post { openInNewTab(appContext, uri, fromCurrent = true) }
            return null
        }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? =
            GeckoResult.fromValue(ErrorPages.create(uri, error))
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            if (session !== MainTab.session) return
            loading = true
            progress = 5
            notifyChanged()
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            if (session !== MainTab.session) return
            loading = false
            progress = 100
            notifyChanged()
            if (success) recordHistory()
        }

        override fun onProgressChange(session: GeckoSession, progress: Int) {
            if (session !== MainTab.session) return
            MainTab.progress = progress
            notifyChanged()
        }

        override fun onSecurityChange(
            session: GeckoSession,
            securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
        ) {
            if (session !== MainTab.session) return
            secure = securityInfo.isSecure
            notifyChanged()
        }

        override fun onSessionStateChange(session: GeckoSession, sessionState: GeckoSession.SessionState) {
            if (session !== MainTab.session) return
            activeTab?.state = sessionState
        }
    }

    private val content = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            if (session !== MainTab.session) return
            MainTab.title = title ?: ""
            activeTab?.title = MainTab.title
            notifyChanged()
        }

        override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
            if (session !== MainTab.session) return
            MainTab.fullScreen = fullScreen
            listener?.onFullScreenChanged(fullScreen)
        }

        override fun onContextMenu(
            session: GeckoSession,
            screenX: Int,
            screenY: Int,
            element: GeckoSession.ContentDelegate.ContextElement,
        ) {
            if (session !== MainTab.session) return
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

    /** Inhaltsprozess abgestürzt oder vom System beendet → Tab neu aufbauen und Zustand wiederherstellen. */
    private fun recover(crashed: GeckoSession) {
        if (crashed !== session) return
        val now = SystemClock.elapsedRealtime()
        crashTimes.removeAll { now - it > 60_000 }
        crashTimes.add(now)
        val crashLoop = crashTimes.size >= 3
        closeSession(crashed)
        val tab = activeTab
        if (crashLoop) {
            // Seite stürzt immer wieder ab → nicht erneut laden.
            tab?.state = null
            tab?.url = ""
            tab?.let { deleteTabState(it.id) }
            resetPageInfo()
        }
        ensureOpen(appContext)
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
