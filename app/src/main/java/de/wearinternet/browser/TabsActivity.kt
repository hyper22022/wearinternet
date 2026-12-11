package de.wearinternet.browser

import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Tabverwaltung: Tabs wechseln, schließen und neue öffnen.
 * Nur der sichtbare Tab ist geladen – die übrigen kosten weder Akku noch Speicher.
 */
class TabsActivity : BaseActivity() {
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (s, l) = Ui.scrollList(this)
        scroll = s
        list = l
        setContentView(scroll)
        MainTab.ensureOpen(this) // lädt die gespeicherte Tab-Liste, falls nötig
        render()
    }

    override fun onStart() {
        super.onStart()
        scroll.requestFocus()
    }

    override fun rotaryTarget(): View = scroll

    private fun render() {
        val y = scroll.scrollY
        list.removeAllViews()
        val tabs = MainTab.tabs
        list.addHeader(if (tabs.size == 1) "1 Tab" else "${tabs.size} Tabs", big = true)

        list.addChip("+  Neuer Tab") {
            val home = Prefs(this).homepage
            MainTab.newTab(this, home.takeIf { UrlUtils.isWebUrl(it) })
            finish()
        }

        val activeId = MainTab.activeTab?.id
        tabs.forEach { tab ->
            val active = tab.id == activeId
            val host = if (UrlUtils.isWebUrl(tab.url)) UrlUtils.host(tab.url) else ""
            val subtitle = listOfNotNull(if (active) "● geöffnet" else null, host.ifEmpty { null }).joinToString(" · ")
            val chip = list.addChip(tab.label, subtitle.ifEmpty { null }) {
                MainTab.switchTo(this, tab.id)
                finish()
            }
            chip.accent(active)
            chip.trailing(closeButton { close(tab) })
        }

        if (tabs.size > 1) {
            list.addChip("✕  Alle Tabs schließen") {
                Ui.confirm(this, "Alle ${tabs.size} Tabs schließen?", null, "Schließen") {
                    MainTab.closeAllTabs(this)
                    finish()
                }
            }
        }
        list.addNote("Links aus anderen Apps und Links, die ein neues Fenster öffnen, landen in einem neuen Tab. „Zurück“ auf dessen erster Seite schließt ihn wieder.")
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun close(tab: TabInfo) {
        val wasLast = MainTab.tabCount <= 1
        MainTab.closeTab(this, tab.id)
        if (wasLast) finish() else render()
    }

    private fun closeButton(onClick: () -> Unit): TextView = TextView(this).apply {
        text = "✕"
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(Ui.TEXT_DIM)
        contentDescription = "Tab schließen"
        background = Ui.pressable(this@TabsActivity, 0x33FFFFFF, 16f)
        val size = Ui.dp(this@TabsActivity, 32f)
        layoutParams = LinearLayout.LayoutParams(size, size).apply { marginStart = Ui.dp(this@TabsActivity, 6f) }
        setOnClickListener {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }
}
