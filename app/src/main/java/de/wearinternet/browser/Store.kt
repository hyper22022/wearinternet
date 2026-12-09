package de.wearinternet.browser

import android.content.Context
import android.util.AtomicFile
import androidx.annotation.MainThread
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

data class Entry(val url: String, val title: String, val time: Long)

/** Kleine JSON-Liste im privaten App-Speicher; Schreiben atomar im Hintergrund. */
class EntryList(context: Context, fileName: String, private val maxSize: Int) {
    private val file = AtomicFile(File(context.applicationContext.filesDir, fileName))
    private var items: MutableList<Entry>? = null

    @MainThread
    fun all(): List<Entry> = load()

    @MainThread
    fun contains(url: String): Boolean = load().any { it.url == url }

    /** Fügt oben ein; ein bestehender Eintrag mit gleicher Adresse wird ersetzt. */
    @MainThread
    fun addTop(url: String, title: String) {
        val list = load()
        list.removeAll { it.url == url }
        list.add(0, Entry(url, title.take(300), System.currentTimeMillis()))
        while (list.size > maxSize) list.removeAt(list.size - 1)
        save()
    }

    @MainThread
    fun remove(url: String) {
        if (load().removeAll { it.url == url }) save()
    }

    @MainThread
    fun clear() {
        load().clear()
        save()
    }

    private fun load(): MutableList<Entry> {
        items?.let { return it }
        val list = mutableListOf<Entry>()
        try {
            val arr = JSONArray(String(file.readFully(), Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("u")
                if (UrlUtils.isWebUrl(url)) list.add(Entry(url, o.optString("t"), o.optLong("d")))
            }
        } catch (_: Exception) {
            // Datei fehlt oder ist beschädigt → leere Liste.
        }
        items = list
        return list
    }

    private fun save() {
        val snapshot = load().toList()
        io.execute {
            val arr = JSONArray()
            snapshot.forEach { arr.put(JSONObject().put("u", it.url).put("t", it.title).put("d", it.time)) }
            val out = try {
                file.startWrite()
            } catch (_: Exception) {
                return@execute
            }
            try {
                out.write(arr.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(out)
            } catch (_: Exception) {
                file.failWrite(out)
            }
        }
    }

    companion object {
        private val io = Executors.newSingleThreadExecutor()
    }
}

object Store {
    private var bookmarkList: EntryList? = null
    private var historyList: EntryList? = null

    fun bookmarks(context: Context): EntryList =
        bookmarkList ?: EntryList(context, "bookmarks.json", 500).also { bookmarkList = it }

    fun history(context: Context): EntryList =
        historyList ?: EntryList(context, "history.json", 300).also { historyList = it }
}
