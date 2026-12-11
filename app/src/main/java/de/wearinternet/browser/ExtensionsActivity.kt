package de.wearinternet.browser

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.mozilla.geckoview.WebExtension

/** Erweiterungen verwalten: installieren, aktivieren/deaktivieren, Einstellungen, entfernen, Updates. */
class ExtensionsActivity : BaseActivity() {
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private val listener: () -> Unit = { if (!isFinishing) render() }
    private val icons = HashMap<String, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (s, l) = Ui.scrollList(this)
        scroll = s
        list = l
        setContentView(s)
        Gecko.runtime(this) // stellt sicher, dass Gecko und die Erweiterungsverwaltung laufen
        Extensions.addListener(listener)
        render()
        Extensions.refresh()
    }

    override fun onDestroy() {
        Extensions.removeListener(listener)
        super.onDestroy()
    }

    override fun rotaryTarget(): View = scroll

    private fun render() {
        list.removeAllViews()
        list.addHeader("Erweiterungen", big = true)

        val extensions = Extensions.installed.values.toList()
        if (extensions.isEmpty()) list.addNote("Noch keine Erweiterungen geladen …")
        extensions.forEach { ext ->
            val meta = ext.metaData
            val builtIn = ext.id == Extensions.UBLOCK_ID
            val state = when {
                !meta.enabled -> "aus"
                else -> "aktiv"
            }
            val sub = listOfNotNull(meta.version, state, if (builtIn) "eingebaut" else null).joinToString(" · ")
            val chip = list.addChip(meta.name ?: ext.id, sub) { showDetails(ext) }
            chip.accent(builtIn && meta.enabled)
            icons[ext.id]?.let { chip.trailing(iconView(it)) } ?: loadIcon(ext)
        }

        list.addHeader("Hinzufügen")
        list.addChip("🌐  addons.mozilla.org öffnen", "Für Android geeignete Erweiterungen") {
            MainTab.openInNewTab(this, "https://addons.mozilla.org/android/", fromCurrent = true)
            MainTab.bringToFront(this)
            finish()
        }
        list.addChip("⌨  Per Name oder Link", "z. B. darkreader oder https://…/x.xpi") { askInstall() }
        list.addChip("⟳  Auf Updates prüfen") { Extensions.checkUpdates(force = true) }
        list.addNote(
            "Nur von Mozilla signierte Erweiterungen, die auch mit Firefox für Android laufen. " +
                "Auf der Uhr sind 2–3 schlanke Erweiterungen sinnvoll."
        )
    }

    private fun iconView(bitmap: Bitmap): ImageView = ImageView(this).apply {
        setImageDrawable(BitmapDrawable(resources, bitmap))
        val size = Ui.dp(this@ExtensionsActivity, 26f)
        layoutParams = LinearLayout.LayoutParams(size, size)
    }

    private fun loadIcon(ext: WebExtension) {
        val icon = ext.metaData.icon
        icon.getBitmap(Ui.dp(this, 26f)).accept({ bmp ->
            if (bmp != null && !isFinishing) {
                icons[ext.id] = bmp
                render()
            }
        }, { _ -> })
    }

    private fun askInstall() {
        Ui.textInput(
            this,
            "Erweiterung installieren",
            "",
            "Name auf addons.mozilla.org oder https-Link",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ) { input ->
            val text = input.trim()
            when {
                text.isEmpty() -> Unit
                UrlUtils.scheme(text) == "https" -> Extensions.installFromUrl(text, userInitiated = true)
                Regex("^[A-Za-z0-9._-]{2,100}$").matches(text) -> {
                    // Kurzname (Slug) aus der Adresse auf addons.mozilla.org, z. B. "darkreader".
                    Extensions.installFromUrl(
                        "https://addons.mozilla.org/firefox/downloads/latest/$text/latest.xpi",
                        userInitiated = true,
                    )
                }
                else -> Ui.toast(this, "Bitte Kurzname oder https-Link eingeben")
            }
        }
    }

    private fun showDetails(ext: WebExtension) {
        val meta = ext.metaData
        val builtIn = ext.id == Extensions.UBLOCK_ID
        val actions = ArrayList<Pair<String, () -> Unit>>()
        if (meta.enabled) Extensions.actionFor(ext.id)?.let { action ->
            // Liste schließen, damit das Fenster direkt über der Webseite liegt (sonst kann z. B.
            // Bitwarden die Felder der angehaltenen Seite nicht ausfüllen).
            actions.add("Öffnen" to {
                finish()
                action.click()
            })
        }
        if (!meta.optionsPageUrl.isNullOrEmpty()) actions.add("Einstellungen öffnen" to { Extensions.openOptions(ext) })
        actions.add((if (meta.enabled) "Deaktivieren" else "Aktivieren") to { Extensions.setEnabled(ext, !meta.enabled) })
        actions.add(
            (if (meta.allowedInPrivateBrowsing) "Im privaten Modus verbieten" else "Im privaten Modus erlauben") to
                { Extensions.setAllowedInPrivate(ext, !meta.allowedInPrivateBrowsing) }
        )
        if (!builtIn) {
            actions.add("Entfernen" to {
                Ui.confirm(this, "„${meta.name ?: ext.id}“ entfernen?", null, "Entfernen") { Extensions.uninstall(ext) }
            })
        }
        val info = buildString {
            meta.description?.takeIf { it.isNotBlank() }?.let { append(it.take(300)).append("\n\n") }
            append("Version ").append(meta.version)
            meta.creatorName?.let { append("\nvon ").append(it) }
            if (builtIn) append("\nFest eingebaut (nur deaktivierbar).")
        }
        Ui.dialog(this)
            .setTitle(meta.name ?: ext.id)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .setNegativeButton("Schließen", null)
            .setNeutralButton("Info") { _, _ -> Ui.dialog(this).setTitle(meta.name).setMessage(info).setPositiveButton("OK", null).show() }
            .show()
    }
}
