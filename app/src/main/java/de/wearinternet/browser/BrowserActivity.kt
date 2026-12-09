package de.wearinternet.browser

import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import de.wearinternet.browser.update.Updater
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength

/**
 * Vollbild-Browser für die Uhr.
 *  - Freies Scrollen in alle Richtungen + Zwei-Finger-/Doppeltipp-Zoom (GeckoView, Zoom auf allen Seiten erzwungen)
 *  - Lünette/Drehkrone scrollt senkrecht oder waagerecht
 *  - Swipe-Lock: Wischen schließt den Browser nicht (Theme), Zurück über die untere Taste
 *  - Kleiner Menüknopf unten (Tippen = Menü, lange drücken = Zurück), blendet sich beim Scrollen aus
 *  - Akku: Seite pausiert, sobald die App nicht sichtbar oder das Display aus ist; nach Zeitablauf geschlossen
 */
class BrowserActivity : BaseActivity(), MainTab.Listener {

    companion object {
        const val ACTION_SHOW = "de.wearinternet.browser.SHOW"
        private const val BUTTON_ALPHA = 0.6f
    }

    private lateinit var prefs: Prefs
    private lateinit var geckoView: GeckoView
    private lateinit var progressBar: ProgressBar
    private lateinit var menuButton: TextView
    private lateinit var menuOverlay: FrameLayout
    private lateinit var menuScroll: ScrollView
    private lateinit var menuList: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var buttonHidden = false
    private var screenReceiver: BroadcastReceiver? = null

    private val showButtonRunnable = Runnable {
        buttonHidden = false
        if (::menuButton.isInitialized) menuButton.animate().alpha(BUTTON_ALPHA).setDuration(150).start()
    }

    private val extensionListener: () -> Unit = { if (menuVisible) buildMenu() }

    private val menuVisible: Boolean
        get() = ::menuOverlay.isInitialized && menuOverlay.visibility == View.VISIBLE

    private val inputLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringExtra(UrlInputActivity.EXTRA_RESULT) ?: return@registerForActivityResult
        val url = UrlUtils.fromUserInput(text, prefs) ?: return@registerForActivityResult
        hideMenu()
        MainTab.load(this, url)
    }

    private val listLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val url = result.data?.getStringExtra(EntryListActivity.EXTRA_URL) ?: return@registerForActivityResult
        if (UrlUtils.isWebUrl(url)) {
            hideMenu()
            MainTab.load(this, url)
        }
    }

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                menuVisible && MainTab.hasPage -> hideMenu()
                MainTab.fullScreen -> MainTab.session?.exitFullScreen()
                !menuVisible && MainTab.canGoBack -> MainTab.session?.goBack()
                else -> moveTaskToBack(true) // zurück zum Zifferblatt, Seite bleibt erhalten
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        buildLayout()

        MainTab.ensureOpen(this)
        attachSession()
        MainTab.listener = this
        Extensions.addListener(extensionListener)
        onBackPressedDispatcher.addCallback(this, backCallback)
        registerScreenReceiver()

        val handled = savedInstanceState == null && handleIntent(intent)
        if (!handled && !MainTab.hasPage && !MainTab.restored) {
            val home = prefs.homepage
            if (UrlUtils.isWebUrl(home)) MainTab.load(this, home) else showMenu()
        }
        updateChrome()
    }

    private fun buildLayout() {
        val round = Ui.isRound(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val match = FrameLayout.LayoutParams.MATCH_PARENT

        geckoView = GeckoView(this).apply { setAutofillEnabled(false) }
        root.addView(geckoView, FrameLayout.LayoutParams(match, match))
        Ui.applyWebInsets(geckoView, prefs.roundInset)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
            visibility = View.GONE
        }
        val barWidth = (resources.displayMetrics.widthPixels * 0.45f).toInt()
        root.addView(progressBar, FrameLayout.LayoutParams(barWidth, Ui.dp(this, 4f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = Ui.dp(this@BrowserActivity, if (round) 8f else 2f)
        })

        menuButton = TextView(this).apply {
            text = "•••"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.pressable(this@BrowserActivity, 0xCC24282C.toInt(), 16f)
            contentDescription = "Menü (lange drücken: zurück)"
            alpha = BUTTON_ALPHA
            setOnClickListener { showMenu() }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (MainTab.canGoBack) MainTab.session?.goBack() else showMenu()
                true
            }
        }
        root.addView(menuButton, FrameLayout.LayoutParams(Ui.dp(this, 44f), Ui.dp(this, 28f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = Ui.dp(this@BrowserActivity, if (round) 6f else 3f)
        })

        menuOverlay = FrameLayout(this).apply {
            setBackgroundColor(0xF2000000.toInt())
            visibility = View.GONE
            isClickable = true
        }
        val (scroll, list) = Ui.scrollList(this)
        menuScroll = scroll
        menuList = list
        menuOverlay.addView(scroll, FrameLayout.LayoutParams(match, match))
        root.addView(menuOverlay, FrameLayout.LayoutParams(match, match))

        setContentView(root)
    }

    // ---------------- Lebenszyklus / Akku ----------------

    override fun onStart() {
        super.onStart()
        MainTab.cancelSuspend()
        val session = MainTab.ensureOpen(this)
        attachSession()
        session.setActive(true)
        Gecko.runtime(this).webExtensionController.setTabActive(session, true)
        updateChrome()
    }

    override fun onResume() {
        super.onResume()
        Ui.applyWebInsets(geckoView, prefs.roundInset) // falls in den Einstellungen geändert
        MainTab.session?.setFocused(true)
        Extensions.checkUpdates(force = false)
        Updater.checkInBackground(this, force = false) { if (menuVisible) buildMenu() }
    }

    override fun onPause() {
        MainTab.session?.setFocused(false)
        super.onPause()
    }

    override fun onStop() {
        // Nicht sichtbar → Seite anhalten (keine Timer, kein Rendern, Medien pausiert).
        MainTab.session?.setActive(false)
        MainTab.pauseMedia()
        MainTab.persistState()
        if (!isChangingConfigurations) MainTab.scheduleSuspend(prefs.backgroundTimeoutMin * 60_000L)
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacks(showButtonRunnable)
        if (MainTab.listener === this) MainTab.listener = null
        Extensions.removeListener(extensionListener)
        screenReceiver?.let { unregisterReceiver(it) }
        screenReceiver = null
        if (::geckoView.isInitialized) geckoView.releaseSession()
        super.onDestroy()
    }

    /** Display aus → sofort pausieren, auch wenn die Activity formal noch sichtbar ist. */
    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        MainTab.session?.setActive(false)
                        MainTab.pauseMedia()
                    }
                    Intent.ACTION_SCREEN_ON ->
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) MainTab.session?.setActive(true)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        screenReceiver = receiver
    }

    private fun attachSession() {
        val s = MainTab.session ?: return
        if (geckoView.session === s) return
        try {
            geckoView.releaseSession()
            geckoView.setSession(s)
            geckoView.coverUntilFirstPaint(Color.BLACK)
        } catch (e: IllegalStateException) {
            // Sitzung hängt noch kurz an einer alten Ansicht (Neuaufbau) → wenige Male erneut versuchen.
            if (attachRetries++ < 5) handler.postDelayed({ if (!isDestroyed) attachSession() }, 200)
        }
    }

    private var attachRetries = 0

    // ---------------- Links von außen ----------------

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?): Boolean {
        when (intent?.action) {
            Intent.ACTION_VIEW -> {
                val url = UrlUtils.fromExternal(intent.dataString)
                if (url == null) {
                    Ui.toast(this, "Dieser Link kann nicht geöffnet werden")
                    return false
                }
                hideMenu()
                MainTab.load(this, url)
                return true
            }
            Intent.ACTION_WEB_SEARCH -> {
                val query = intent.getStringExtra(SearchManager.QUERY)?.trim().orEmpty()
                val url = if (query.isEmpty()) null else UrlUtils.fromUserInput(query, prefs)
                if (url != null) {
                    hideMenu()
                    MainTab.load(this, url)
                    return true
                }
            }
            ACTION_SHOW -> {
                hideMenu()
                return true
            }
        }
        return false
    }

    // ---------------- Lünette ----------------

    override fun rotaryTarget(): View? = if (menuVisible) menuScroll else null

    override fun onRotary(delta: Float): Boolean {
        if (menuVisible) return super.onRotary(delta)
        val session = MainTab.session ?: return false
        val f = (delta * prefs.rotaryFraction()).coerceIn(-0.9, 0.9)
        val pzc = session.panZoomController
        if (prefs.rotaryHorizontal) {
            pzc.scrollBy(ScreenLength.fromVisualViewportWidth(f), ScreenLength.zero(), PanZoomController.SCROLL_BEHAVIOR_SMOOTH)
        } else {
            pzc.scrollBy(ScreenLength.zero(), ScreenLength.fromVisualViewportHeight(f), PanZoomController.SCROLL_BEHAVIOR_SMOOTH)
        }
        return true
    }

    // ---------------- Menü ----------------

    private fun showMenu() {
        buildMenu()
        menuOverlay.visibility = View.VISIBLE
        updateChrome()
        menuScroll.scrollTo(0, 0)
        menuScroll.requestFocus()
    }

    private fun hideMenu() {
        if (!::menuOverlay.isInitialized) return
        menuOverlay.visibility = View.GONE
        updateChrome()
    }

    private fun buildMenu() {
        val l = menuList
        l.removeAllViews()
        val hasPage = MainTab.hasPage
        val isWeb = UrlUtils.isWebUrl(MainTab.url)

        if (hasPage) {
            l.addHeader(MainTab.title.ifBlank { UrlUtils.host(MainTab.url) }, big = true)
            val lock = when {
                !isWeb -> "🧩 "
                MainTab.secure -> "🔒 "
                else -> "⚠ unsicher · "
            }
            l.addNote(lock + UrlUtils.host(MainTab.url) + if (MainTab.isPrivate) " · privat" else "")
        } else {
            l.addHeader("WearInternet", big = true)
            if (MainTab.isPrivate) l.addNote("Privater Modus")
        }

        l.addChip("🔍  Suchen / Adresse") { openUrlInput() }

        l.addView(
            Ui.row(
                this,
                Ui.roundButton(this, "←", "Zurück", MainTab.canGoBack) {
                    hideMenu()
                    MainTab.session?.goBack()
                },
                Ui.roundButton(this, if (MainTab.loading) "✕" else "⟳", if (MainTab.loading) "Stopp" else "Neu laden", hasPage) {
                    hideMenu()
                    if (MainTab.loading) MainTab.session?.stop() else MainTab.session?.reload()
                },
                Ui.roundButton(this, "→", "Vor", MainTab.canGoForward) {
                    hideMenu()
                    MainTab.session?.goForward()
                },
            )
        )

        if (isWeb) {
            val bookmarks = Store.bookmarks(this)
            val isBookmarked = bookmarks.contains(MainTab.url)
            l.addChip(if (isBookmarked) "★  Lesezeichen entfernen" else "☆  Lesezeichen setzen") {
                if (isBookmarked) {
                    bookmarks.remove(MainTab.url)
                } else {
                    bookmarks.addTop(MainTab.url, MainTab.title.ifBlank { UrlUtils.host(MainTab.url) })
                    Ui.toast(this, "Lesezeichen gespeichert")
                }
                buildMenu()
            }
        }
        l.addChip("📑  Lesezeichen") { openList(EntryListActivity.MODE_BOOKMARKS) }
        l.addChip("🕘  Verlauf") { openList(EntryListActivity.MODE_HISTORY) }

        val actions = Extensions.actions()
        if (actions.isNotEmpty()) {
            l.addHeader("Erweiterungen")
            actions.forEach { entry ->
                val name = entry.extension.metaData.name ?: "Erweiterung"
                val badge = entry.action.badgeText?.takeIf { it.isNotBlank() }
                val title = entry.action.title?.takeIf { it.isNotBlank() } ?: name
                l.addChip("🧩  $title", if (badge != null) "$name · $badge" else name) {
                    hideMenu()
                    entry.action.click()
                }
            }
        }

        l.addHeader("Ansicht")
        l.addToggle("Desktop-Ansicht", "Ganze Seite, frei scrollen & zoomen", MainTab.isDesktopMode) { on ->
            hideMenu()
            MainTab.setDesktopMode(on)
        }
        l.addToggle("Lünette waagerecht", "Drehen scrollt seitwärts", prefs.rotaryHorizontal) { on ->
            prefs.rotaryHorizontal = on
        }
        if (hasPage) {
            l.addChip("⬆  Nach oben") {
                hideMenu()
                MainTab.session?.panZoomController?.scrollToTop()
            }
        }

        l.addHeader("Browser")
        val update = Updater.availableUpdateName(this)
        if (update != null) {
            l.addChip("⬇  Update auf $update", "Neue Version installieren") { Updater.install(this) }.accent(true)
        }
        l.addChip("🧩  Erweiterungen") { startActivity(Intent(this, ExtensionsActivity::class.java)) }
        l.addChip("⚙  Einstellungen") { startActivity(Intent(this, SettingsActivity::class.java)) }
        l.addChip("✕  Browser schließen", "Seite schließen, Akku sparen") { exitBrowser() }
    }

    private fun openUrlInput() {
        val initial = if (UrlUtils.isWebUrl(MainTab.url)) MainTab.url else ""
        inputLauncher.launch(Intent(this, UrlInputActivity::class.java).putExtra(UrlInputActivity.EXTRA_INITIAL, initial))
    }

    private fun openList(mode: Int) {
        listLauncher.launch(Intent(this, EntryListActivity::class.java).putExtra(EntryListActivity.EXTRA_MODE, mode))
    }

    private fun exitBrowser() {
        hideMenu()
        MainTab.persistState()
        MainTab.cancelSuspend()
        MainTab.suspendSession()
        finishAndRemoveTask()
    }

    private fun updateChrome() {
        if (!::progressBar.isInitialized) return
        val full = MainTab.fullScreen
        progressBar.visibility = if (MainTab.loading && !full && !menuVisible) View.VISIBLE else View.GONE
        progressBar.progress = MainTab.progress
        menuButton.visibility = if (full || menuVisible) View.GONE else View.VISIBLE
    }

    // ---------------- MainTab.Listener ----------------

    override fun onStateChanged() {
        updateChrome()
    }

    override fun onFullScreenChanged(fullScreen: Boolean) {
        if (fullScreen) {
            hideMenu()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateChrome()
    }

    override fun onScrolled() {
        if (menuVisible) return
        if (!buttonHidden) {
            buttonHidden = true
            menuButton.animate().alpha(0f).setDuration(120).start()
        }
        handler.removeCallbacks(showButtonRunnable)
        handler.postDelayed(showButtonRunnable, 1200)
    }

    override fun onContextMenu(element: GeckoSession.ContentDelegate.ContextElement) {
        val link = element.linkUri ?: return
        if (!UrlUtils.isWebUrl(link)) return
        val label = element.linkText?.takeIf { it.isNotBlank() } ?: element.title?.takeIf { it.isNotBlank() }
        Ui.dialog(this)
            .setTitle(label ?: UrlUtils.host(link))
            .setItems(arrayOf("Link öffnen", "Als Lesezeichen speichern", "Adresse anzeigen")) { _, which ->
                when (which) {
                    0 -> MainTab.load(this, link)
                    1 -> {
                        Store.bookmarks(this).addTop(link, label ?: UrlUtils.host(link))
                        Ui.toast(this, "Lesezeichen gespeichert")
                    }
                    else -> Ui.dialog(this).setMessage(link).setPositiveButton("OK", null).show()
                }
            }
            .show()
    }

    override fun onSessionReplaced() {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            attachSession()
            MainTab.session?.setActive(true)
        }
        updateChrome()
    }
}
