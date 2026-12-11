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
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import de.wearinternet.browser.update.AutoUpdate
import de.wearinternet.browser.update.Updater
import org.mozilla.geckoview.GeckoSession
import kotlin.math.abs

/**
 * Browser für die runde Uhr.
 *  - Standard "Ganz sichtbar": Die Seite liegt komplett innerhalb des Kreises, nichts wird abgeschnitten.
 *    Oben im freien Rand stehen Adresse und Ladebalken, unten Zurück / Menü / Neu laden.
 *  - Andere Rand-Stufen: Seite größer, Menüknopf schwebt unten und blendet sich beim Scrollen aus.
 *  - Freies Scrollen + Zwei-Finger-/Doppeltipp-Zoom; Lünette scrollt flüssig über Geckos APZ.
 *  - Über den Rand schieben: Am Seitenende wandert die ganze Seite mit, abgeschnittene Ecken werden sichtbar.
 *  - Swipe-Lock: Wischen schließt den Browser nicht (Theme), Zurück über die untere Taste.
 *  - Akku: Seite pausiert, sobald die App nicht sichtbar oder das Display aus ist; nach Zeitablauf geschlossen.
 */
class BrowserActivity : BaseActivity(), MainTab.Listener {

    companion object {
        const val ACTION_SHOW = "de.wearinternet.browser.SHOW"
        private const val BUTTON_ALPHA = 0.6f
    }

    private lateinit var prefs: Prefs
    private lateinit var geckoView: PanGeckoView
    private lateinit var edgePan: EdgePanLayout
    private var panUrl = ""

    // Schwebende Bedienelemente (Rand-Stufen ohne freien Platz oben/unten)
    private lateinit var overlayProgress: ProgressBar
    private lateinit var overlayBar: LinearLayout
    private lateinit var overlayMenuButton: TextView
    private lateinit var overlayBack: TextView
    private lateinit var overlayForward: TextView

    // Bedienelemente in den freien Rändern ("Ganz sichtbar")
    private lateinit var topBand: LinearLayout
    private lateinit var hostLabel: TextView
    private lateinit var bandProgress: ProgressBar
    private lateinit var bottomBand: LinearLayout
    private lateinit var bandBack: TextView
    private lateinit var bandReload: TextView

    private lateinit var menuOverlay: FrameLayout
    private lateinit var menuScroll: ScrollView
    private lateinit var menuList: LinearLayout

    private val handler = Handler(Looper.getMainLooper())
    private var screenReceiver: BroadcastReceiver? = null
    private var attachRetries = 0

    private var bandMode = false
    private var appliedInset = -1
    private var shownHostText: String? = null
    private var shownLoading: Boolean? = null

    // Menüknopf beim Scrollen ausblenden – über eigene Touch-Erkennung statt Scroll-Meldungen von Gecko.
    private var buttonHidden = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMoved = false
    private var touchSlop = 0

    private val showButtonRunnable = Runnable {
        buttonHidden = false
        if (::overlayBar.isInitialized) overlayBar.animate().alpha(1f).setDuration(150).start()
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
                // Tab wurde aus einem anderen geöffnet (Link in neuem Fenster) → schließen, zurück zum Ursprung.
                !menuVisible && MainTab.canCloseToParent -> MainTab.activeTab?.let { MainTab.closeTab(this@BrowserActivity, it.id) }
                else -> moveTaskToBack(true) // zurück zum Zifferblatt, Seite bleibt erhalten
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        buildLayout()
        applyLayoutMode()

        MainTab.ensureOpen(this)
        attachSession()
        MainTab.listener = this
        Extensions.addListener(extensionListener)
        onBackPressedDispatcher.addCallback(this, backCallback)
        registerScreenReceiver()
        Updater.afterStart(this)
        AutoUpdate.ensureScheduled(this)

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
        val wrap = FrameLayout.LayoutParams.WRAP_CONTENT
        val screenWidth = resources.displayMetrics.widthPixels

        geckoView = PanGeckoView(this).apply { setAutofillEnabled(false) }
        edgePan = EdgePanLayout(this).apply { attach(geckoView) }
        root.addView(edgePan, FrameLayout.LayoutParams(match, match))

        // --- Rand oben: Adresse + Ladebalken
        hostLabel = TextView(this).apply {
            textSize = 11f
            setTextColor(Ui.TEXT_DIM)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (screenWidth * 0.62f).toInt()
        }
        bandProgress = progressBar().apply { visibility = View.INVISIBLE }
        topBand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            setPadding(0, 0, 0, Ui.dp(this@BrowserActivity, 3f))
            visibility = View.GONE
            addView(hostLabel, LinearLayout.LayoutParams(wrap, wrap))
            addView(bandProgress, LinearLayout.LayoutParams((screenWidth * 0.5f).toInt(), Ui.dp(this@BrowserActivity, 3f)).apply {
                topMargin = Ui.dp(this@BrowserActivity, 3f)
            })
        }
        root.addView(topBand, FrameLayout.LayoutParams(match, 0, Gravity.TOP))

        // --- Rand unten: Zurück / Menü / Neu laden
        bandBack = bandButton("←", "Zurück") { goBackOrCloseTab() }
        val bandMenu = bandButton("•••", "Menü") { showMenu() }
        bandReload = bandButton("⟳", "Neu laden") {
            if (MainTab.loading) MainTab.session?.stop() else MainTab.session?.reload()
        }
        bottomBand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            setPadding(0, Ui.dp(this@BrowserActivity, 5f), 0, 0)
            visibility = View.GONE
            val gap = Ui.dp(this@BrowserActivity, 6f)
            addView(bandBack, LinearLayout.LayoutParams(Ui.dp(this@BrowserActivity, 38f), Ui.dp(this@BrowserActivity, 30f)))
            addView(bandMenu, LinearLayout.LayoutParams(Ui.dp(this@BrowserActivity, 46f), Ui.dp(this@BrowserActivity, 30f)).apply {
                marginStart = gap
                marginEnd = gap
            })
            addView(bandReload, LinearLayout.LayoutParams(Ui.dp(this@BrowserActivity, 38f), Ui.dp(this@BrowserActivity, 30f)))
        }
        root.addView(bottomBand, FrameLayout.LayoutParams(match, 0, Gravity.BOTTOM))

        // --- Schwebende Variante
        overlayProgress = progressBar().apply { visibility = View.GONE }
        root.addView(overlayProgress, FrameLayout.LayoutParams((screenWidth * 0.45f).toInt(), Ui.dp(this, 4f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = Ui.dp(this@BrowserActivity, if (round) 8f else 2f)
        })
        overlayMenuButton = overlayButton("•••", "Menü (lange drücken: zurück)", 13f).apply {
            setOnClickListener { showMenu() }
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                if (MainTab.canGoBack) MainTab.session?.goBack() else showMenu()
                true
            }
        }
        overlayBack = overlayButton("‹", "Zurück", 17f).apply {
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                goBackOrCloseTab()
            }
        }
        overlayForward = overlayButton("›", "Vor", 17f).apply {
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                MainTab.session?.goForward()
            }
        }
        val small = Ui.dp(this, 26f)
        val gap = Ui.dp(this, 4f)
        overlayBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(overlayBack, LinearLayout.LayoutParams(small, small))
            addView(overlayMenuButton, LinearLayout.LayoutParams(Ui.dp(this@BrowserActivity, 44f), small).apply {
                marginStart = gap
                marginEnd = gap
            })
            addView(overlayForward, LinearLayout.LayoutParams(small, small))
        }
        // Auf runden Displays etwas höher, damit die äußeren Pfeile nicht im Rund verschwinden.
        root.addView(overlayBar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = Ui.dp(this@BrowserActivity, if (round) 14f else 3f)
        })

        // --- Menü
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

    private fun overlayButton(glyph: String, description: String, size: Float): TextView =
        TextView(this).apply {
            text = glyph
            textSize = size
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Color.WHITE)
            background = Ui.pressable(this@BrowserActivity, 0xCC24282C.toInt(), 14f)
            contentDescription = description
            alpha = BUTTON_ALPHA
        }

    /** Zurück in der Seite; auf der ersten Seite eines aus einem Link geöffneten Tabs: Tab schließen. */
    private fun goBackOrCloseTab() {
        when {
            MainTab.canGoBack -> MainTab.session?.goBack()
            MainTab.canCloseToParent -> MainTab.activeTab?.let { MainTab.closeTab(this, it.id) }
        }
    }

    private fun progressBar(): ProgressBar =
        ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
        }

    private fun bandButton(glyph: String, description: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = glyph
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = Ui.pressable(this@BrowserActivity, Ui.SURFACE, 15f)
            contentDescription = description
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    /** Rand um die Seite anwenden und entscheiden, ob die Bedienelemente in die freien Ränder passen. */
    private fun applyLayoutMode(force: Boolean = false) {
        val level = if (MainTab.fullScreen) 0 else prefs.roundInset
        // "Über den Rand schieben": nicht bei "Ganz sichtbar" (da ist nichts abgeschnitten) und nicht bei Vollbild-Videos.
        edgePan.panEnabled = prefs.edgePan && !MainTab.fullScreen && level != Ui.INSET_FULLY_VISIBLE
        if (!force && level == appliedInset) return
        appliedInset = level
        val vertical = Ui.applyWebInsets(geckoView, level).second
        bandMode = vertical >= Ui.dp(this, 36f)
        if (bandMode) {
            (topBand.layoutParams as FrameLayout.LayoutParams).height = vertical
            (bottomBand.layoutParams as FrameLayout.LayoutParams).height = vertical
            topBand.requestLayout()
            bottomBand.requestLayout()
        }
        shownHostText = null
        shownLoading = null
        updateChrome()
    }

    // ---------------- Lebenszyklus / Akku ----------------

    override fun onStart() {
        super.onStart()
        MainTab.cancelSuspend()
        val session = MainTab.ensureOpen(this)
        attachSession()
        session.setActive(true)
        // Sichtbarer Tab: Gecko soll dessen Inhaltsprozess bevorzugt am Leben halten.
        session.setPriorityHint(GeckoSession.PRIORITY_HIGH)
        Gecko.runtime(this).webExtensionController.setTabActive(session, true)
        updateChrome()
        // Neuer, leerer Tab (z. B. aus der Tab-Liste) → gleich das Menü zum Suchen zeigen.
        if (!MainTab.hasPage && !MainTab.restored && !menuVisible) showMenu()
    }

    override fun onResume() {
        super.onResume()
        applyLayoutMode() // falls in den Einstellungen geändert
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
        MainTab.session?.let {
            it.setActive(false)
            it.setPriorityHint(GeckoSession.PRIORITY_DEFAULT)
        }
        MainTab.persistState()
        if (!isChangingConfigurations) {
            MainTab.scheduleSuspend(prefs.backgroundTimeoutMin * 60_000L)
            Updater.onAppHidden(this) // ein fertig geladenes Update jetzt einspielen
        }
        super.onStop()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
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
                    Intent.ACTION_SCREEN_OFF -> MainTab.session?.setActive(false)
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
            attachRetries = 0
        } catch (e: IllegalStateException) {
            // Sitzung hängt noch kurz an einer alten Ansicht (Neuaufbau) → wenige Male erneut versuchen.
            if (attachRetries++ < 5) handler.postDelayed({ if (!isDestroyed) attachSession() }, 200)
        }
    }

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
                // Links aus anderen Apps (z. B. LinkDash) öffnen in einem neuen Tab.
                MainTab.openInNewTab(this, url, fromCurrent = false)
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

    // ---------------- Eingabe: Touch & Lünette ----------------

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!bandMode && !menuVisible) trackTouchForMenuButton(ev)
        return super.dispatchTouchEvent(ev)
    }

    /** Schwebender Menüknopf: beim Wischen/Zoomen ausblenden, kurz danach wieder zeigen. Kostet keine Gecko-Meldungen. */
    private fun trackTouchForMenuButton(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = ev.rawX
                touchDownY = ev.rawY
                touchMoved = false
            }
            MotionEvent.ACTION_MOVE -> if (!touchMoved &&
                (abs(ev.rawX - touchDownX) > touchSlop || abs(ev.rawY - touchDownY) > touchSlop)
            ) {
                touchMoved = true
                hideMenuButtonBriefly()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                touchMoved = true
                hideMenuButtonBriefly()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (touchMoved) scheduleMenuButtonShow()
        }
    }

    private fun hideMenuButtonBriefly() {
        handler.removeCallbacks(showButtonRunnable)
        if (!buttonHidden) {
            buttonHidden = true
            overlayBar.animate().alpha(0f).setDuration(120).start()
        }
    }

    private fun scheduleMenuButtonShow() {
        handler.removeCallbacks(showButtonRunnable)
        handler.postDelayed(showButtonRunnable, 1200)
    }

    override fun rotaryTarget(): View? = if (menuVisible) menuScroll else null

    override fun onRotary(delta: Float): Boolean {
        if (menuVisible) return super.onRotary(delta)
        val session = MainTab.session ?: return false
        if (!bandMode) {
            hideMenuButtonBriefly()
            scheduleMenuButtonShow()
        }
        scrollWebPage(geckoView, session, delta, prefs.rotaryHorizontal)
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
        l.addChip("🗂  Tabs (${MainTab.tabCount})", MainTab.activeTab?.label) {
            hideMenu()
            startActivity(Intent(this, TabsActivity::class.java))
        }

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
        l.addChip("📥  Downloads", if (Downloads.running.isNotEmpty()) "Lädt gerade …" else null) {
            startActivity(Intent(this, DownloadsActivity::class.java))
        }

        val actions = Extensions.actions()
        if (actions.isNotEmpty()) {
            l.addHeader("Erweiterungen")
            actions.forEach { entry ->
                val name = entry.extension.metaData.name ?: "Erweiterung"
                val title = entry.action.title?.takeIf { it.isNotBlank() } ?: name
                l.addChip("🧩  $title", name) {
                    hideMenu()
                    entry.action.click()
                }
            }
        }

        l.addHeader("Ansicht")
        val insetLabel = Ui.INSET_LABELS.getOrElse(prefs.roundInset) { Ui.INSET_LABELS.last() }
        l.addChip("◯  Rand: $insetLabel", "Wie viel der Seite im runden Display sichtbar ist") { chooseInset() }
        l.addToggle("Desktop-Ansicht", "Alle Seiten wie am PC, frei scrollen & zoomen", MainTab.isDesktopMode) { on ->
            hideMenu()
            prefs.desktopMode = on
            MainTab.setDesktopMode(on)
        }
        l.addToggle("Doppeltipp-Zoom", "Aus = Tippen & Tastatur ~0,3 s schneller", prefs.doubleTapZoom) { on ->
            prefs.doubleTapZoom = on
            Gecko.applyLiveSettings(this)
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
            val hint = if (Updater.willInstallAutomatically(this)) "Kommt automatisch beim Laden – oder jetzt tippen" else "Neue Version installieren"
            l.addChip("⬇  Update auf $update", hint) { Updater.install(this) }.accent(true)
        }
        l.addChip("🧩  Erweiterungen") { startActivity(Intent(this, ExtensionsActivity::class.java)) }
        l.addChip("⚙  Einstellungen") { startActivity(Intent(this, SettingsActivity::class.java)) }
        l.addChip("✕  Browser schließen", "Seite schließen, Akku sparen") { exitBrowser() }
    }

    private fun chooseInset() {
        Ui.dialog(this)
            .setTitle("Rand für runde Anzeige")
            .setSingleChoiceItems(Ui.INSET_LABELS.toTypedArray(), prefs.roundInset) { d, which ->
                prefs.roundInset = which
                d.dismiss()
                applyLayoutMode()
                hideMenu()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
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

    /** Wird bei jedem Ladefortschritt aufgerufen → nur ändern, was sich wirklich geändert hat. */
    private fun updateChrome() {
        if (!::overlayProgress.isInitialized) return
        val full = MainTab.fullScreen
        val menu = menuVisible
        val loading = MainTab.loading
        if (bandMode && !full) {
            overlayProgress.visibility = View.GONE
            overlayBar.visibility = View.GONE
            topBand.visibility = View.VISIBLE
            bottomBand.visibility = View.VISIBLE
            bandProgress.visibility = if (loading) View.VISIBLE else View.INVISIBLE
            if (loading) bandProgress.progress = MainTab.progress
            val host = hostText()
            if (host != shownHostText) {
                shownHostText = host
                hostLabel.text = host
            }
            if (loading != shownLoading) {
                shownLoading = loading
                bandReload.text = if (loading) "✕" else "⟳"
                bandReload.contentDescription = if (loading) "Stopp" else "Neu laden"
            }
            val back = MainTab.canGoBack || MainTab.canCloseToParent
            if (bandBack.isEnabled != back) {
                bandBack.isEnabled = back
                bandBack.alpha = if (back) 1f else 0.35f
            }
        } else {
            topBand.visibility = View.GONE
            bottomBand.visibility = View.GONE
            overlayProgress.visibility = if (loading && !full && !menu) View.VISIBLE else View.GONE
            if (loading) overlayProgress.progress = MainTab.progress
            overlayBar.visibility = if (full || menu) View.GONE else View.VISIBLE
            setArrow(overlayBack, MainTab.canGoBack || MainTab.canCloseToParent)
            setArrow(overlayForward, MainTab.canGoForward)
        }
    }

    private fun setArrow(view: TextView, enabled: Boolean) {
        if (view.isEnabled == enabled) return
        view.isEnabled = enabled
        view.setTextColor(if (enabled) Color.WHITE else 0x40FFFFFF)
    }

    private fun hostText(): String {
        val url = MainTab.url
        val private = if (MainTab.isPrivate) " · privat" else ""
        return when {
            UrlUtils.isWebUrl(url) -> (if (MainTab.secure) "🔒 " else "⚠ ") + UrlUtils.host(url) + private
            UrlUtils.scheme(url) == "moz-extension" -> "🧩 Erweiterung$private"
            else -> "WearInternet$private"
        }
    }

    // ---------------- MainTab.Listener ----------------

    override fun onStateChanged() {
        // Neue Seite → eine Verschiebung über den Rand zurücknehmen.
        if (MainTab.url != panUrl) {
            panUrl = MainTab.url
            edgePan.reset()
        }
        updateChrome()
    }

    override fun onFullScreenChanged(fullScreen: Boolean) {
        if (fullScreen) {
            hideMenu()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        // Vollbild-Videos nutzen den ganzen Bildschirm, danach gilt wieder der eingestellte Rand.
        applyLayoutMode()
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
            MainTab.session?.let {
                it.setActive(true)
                it.setPriorityHint(GeckoSession.PRIORITY_HIGH)
            }
            if (!MainTab.hasPage && !menuVisible) showMenu() else if (MainTab.hasPage && menuVisible) hideMenu()
        }
        updateChrome()
    }

    override fun onSessionClosing() {
        // Ansicht von der Sitzung lösen, bevor sie geschlossen wird (Tab-Wechsel).
        if (::geckoView.isInitialized && geckoView.session != null) {
            try {
                geckoView.releaseSession()
            } catch (_: Exception) {
            }
        }
    }
}
