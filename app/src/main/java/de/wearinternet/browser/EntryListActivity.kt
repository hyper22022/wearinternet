package de.wearinternet.browser

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.DateFormat
import java.util.Date

/** Lesezeichen bzw. Verlauf als schnell scrollbare Liste (Lünette scrollt mit). */
class EntryListActivity : BaseActivity() {
    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_URL = "url"
        const val MODE_BOOKMARKS = 1
        const val MODE_HISTORY = 2
    }

    private sealed class Row {
        class Header(val text: String) : Row()
        class Action(val title: String, val subtitle: String?, val onClick: () -> Unit) : Row()
        class Item(val entry: Entry) : Row()
    }

    private var mode = MODE_BOOKMARKS
    private lateinit var list: RecyclerView
    private val rows = ArrayList<Row>()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getIntExtra(EXTRA_MODE, MODE_BOOKMARKS)
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@EntryListActivity)
            adapter = this@EntryListActivity.adapter
            clipToPadding = false
            isFocusable = true
            isFocusableInTouchMode = true
            Ui.applyListPadding(this)
        }
        setContentView(list)
        reload()
    }

    override fun onStart() {
        super.onStart()
        list.requestFocus()
    }

    override fun rotaryTarget(): View = list

    private fun store(): EntryList = if (mode == MODE_HISTORY) Store.history(this) else Store.bookmarks(this)

    private fun reload() {
        rows.clear()
        val entries = store().all()
        if (mode == MODE_HISTORY) {
            rows.add(Row.Header("Verlauf"))
            if (entries.isNotEmpty()) {
                rows.add(Row.Action("🗑  Verlauf löschen", null) {
                    Ui.confirm(this, "Verlauf löschen?", "Alle ${entries.size} Einträge werden entfernt.", "Löschen") {
                        Store.history(this).clear()
                        reload()
                    }
                })
            }
        } else {
            rows.add(Row.Header("Lesezeichen"))
        }
        if (entries.isEmpty()) {
            rows.add(Row.Action(if (mode == MODE_HISTORY) "Noch kein Verlauf" else "Noch keine Lesezeichen", "Im Menü mit ☆ hinzufügen") {})
        }
        entries.forEach { rows.add(Row.Item(it)) }
        rows.add(Row.Header("Lange drücken zum Entfernen"))
        adapter.notifyDataSetChanged()
    }

    private fun open(entry: Entry) {
        setResult(RESULT_OK, Intent().putExtra(EXTRA_URL, entry.url))
        finish()
    }

    private fun askRemove(entry: Entry) {
        Ui.confirm(this, "Entfernen?", entry.title.ifBlank { entry.url }, "Entfernen") {
            store().remove(entry.url)
            reload()
        }
    }

    private inner class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            if (viewType == 0) {
                Holder(Ui.header(parent.context, "").apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                })
            } else {
                Holder(Chip(parent.context))
            }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val row = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = row.text
                is Row.Action -> (holder.itemView as Chip).apply {
                    bind(row.title, row.subtitle)
                    setOnClickListener { row.onClick() }
                    setOnLongClickListener(null)
                }
                is Row.Item -> (holder.itemView as Chip).apply {
                    val e = row.entry
                    val sub = if (mode == MODE_HISTORY) {
                        UrlUtils.host(e.url) + " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.time))
                    } else {
                        UrlUtils.host(e.url)
                    }
                    bind(e.title.ifBlank { UrlUtils.host(e.url) }, sub)
                    setOnClickListener { open(e) }
                    setOnLongClickListener {
                        askRemove(e)
                        true
                    }
                }
            }
        }
    }
}
