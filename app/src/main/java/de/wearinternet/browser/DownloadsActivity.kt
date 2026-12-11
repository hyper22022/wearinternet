package de.wearinternet.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView

/** Die letzten Downloads (liegen im Android-Ordner "Download"): öffnen, aus der Liste nehmen oder löschen. */
class DownloadsActivity : BaseActivity() {
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            if (Downloads.running.isNotEmpty()) handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (s, l) = Ui.scrollList(this)
        scroll = s
        list = l
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        refresh.run()
        scroll.requestFocus()
    }

    override fun onStop() {
        handler.removeCallbacks(refresh)
        super.onStop()
    }

    override fun rotaryTarget(): View = scroll

    private fun render() {
        val y = scroll.scrollY
        list.removeAllViews()
        list.addHeader("Downloads", big = true)
        Downloads.running.forEach { (name, bytes) ->
            list.addChip("⬇  $name", "Lädt … ${Downloads.formatSize(bytes)}") {}
        }
        val items = Downloads.list(this)
        if (items.isEmpty() && Downloads.running.isEmpty()) {
            list.addNote("Noch keine Downloads. Gespeichert wird im Android-Ordner „Download“.")
        }
        items.forEach { item ->
            val subtitle = Downloads.formatSize(item.size) + " · " +
                DateUtils.getRelativeTimeSpanString(item.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            list.addChip(item.name, subtitle, onLongClick = { askRemove(item) }) { open(item) }
        }
        if (items.isNotEmpty()) list.addNote("Tippen = öffnen · lange drücken = entfernen oder löschen")
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun open(item: Downloads.Item) {
        if (!Downloads.exists(this, item)) {
            Ui.toast(this, "Datei gibt es nicht mehr")
            Downloads.forget(this, item, deleteFile = false)
            render()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse(item.uri), item.mime.ifEmpty { "*/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Ui.toast(this, "Keine App auf der Uhr kann diese Datei öffnen")
        } catch (_: SecurityException) {
            Ui.toast(this, "Datei kann nicht geöffnet werden")
        }
    }

    private fun askRemove(item: Downloads.Item) {
        Ui.dialog(this)
            .setTitle(item.name)
            .setItems(arrayOf("Aus der Liste entfernen", "Datei löschen")) { _, which ->
                if (which == 0) {
                    Downloads.forget(this, item, deleteFile = false)
                    render()
                } else {
                    Ui.confirm(this, "Datei löschen?", item.name, "Löschen") {
                        Downloads.forget(this, item, deleteFile = true)
                        render()
                    }
                }
            }
            .show()
    }
}
