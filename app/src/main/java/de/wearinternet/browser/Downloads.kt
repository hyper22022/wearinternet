package de.wearinternet.browser

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebResponse
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Downloads von Webseiten und Erweiterungen. Nach Rückfrage landen sie im normalen
 * Android-Ordner "Download" (über MediaStore, dafür ist keine Speicher-Berechtigung nötig).
 * Firefox-Erweiterungen (.xpi) gehen stattdessen in den abgesicherten Installationsablauf.
 */
object Downloads {
    private const val MAX_ENTRIES = 30
    private const val PREFS = "downloads"

    class Item(
        val name: String,
        val uri: String,
        val mime: String,
        val size: Long,
        val time: Long,
    )

    /** Laufende Downloads: Name → geladene Bytes (für die Liste). */
    val running = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun handle(context: Context, response: WebResponse) {
        val type = mimeOf(response.headers["Content-Type"])
        if (UrlUtils.isXpi(response.uri) || type == "application/x-xpinstall") {
            closeQuietly(response)
            Extensions.installFromUrl(response.uri, userInitiated = true)
            return
        }
        val body = response.body
        if (body == null) {
            Ui.toast(context, "Download nicht möglich")
            return
        }
        val app = context.applicationContext
        val name = fileName(response, type)
        val length = response.headers["Content-Length"]?.toLongOrNull() ?: -1L
        val activity = ActivityTracker.current
        if (activity == null) {
            closeQuietly(response)
            return
        }
        // Während der Rückfrage nicht abbrechen (Standard wäre 30 s).
        response.setReadTimeoutMillis(5 * 60_000L)
        val host = UrlUtils.host(response.uri).ifEmpty { null }
        val details = buildString {
            append(name)
            if (length > 0) append(" (").append(formatSize(length)).append(")")
            if (host != null) append("\nvon ").append(host)
            append("\n\nWird im Ordner „Download“ gespeichert.")
        }
        var decided = false
        Ui.dialog(activity)
            .setTitle("Datei herunterladen?")
            .setMessage(details)
            .setPositiveButton("Speichern") { _, _ ->
                decided = true
                Ui.toast(app, "Download läuft: $name")
                io.execute { save(app, response, name, type, length) }
            }
            .setNegativeButton("Abbrechen") { _, _ ->
                decided = true
                closeQuietly(response)
            }
            .setOnDismissListener { if (!decided) closeQuietly(response) }
            .show()
    }

    private fun save(app: Context, response: WebResponse, name: String, mime: String, length: Long) {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        var target: Uri? = null
        running[name] = 0L
        try {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Speicher nicht verfügbar")
            target = uri
            var total = 0L
            response.body!!.use { input ->
                resolver.openOutputStream(uri)!!.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        running[name] = total
                    }
                }
            }
            if (length > 0 && total < length) throw IOException("Verbindung abgebrochen")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            // Endgültiger Name (bei gleichnamiger Datei hängt Android " (1)" an).
            val finalName = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: name
            remember(app, Item(finalName, uri.toString(), mime, total, System.currentTimeMillis()))
            main.post { Ui.toast(app, "Gespeichert in Download: $finalName", long = true) }
        } catch (e: Exception) {
            target?.let {
                try {
                    resolver.delete(it, null, null)
                } catch (_: Exception) {
                }
            }
            main.post { Ui.toast(app, "Download fehlgeschlagen: ${e.message ?: name}", long = true) }
        } finally {
            running.remove(name)
            closeQuietly(response)
        }
    }

    // ---------------- Liste der letzten Downloads ----------------

    fun list(context: Context): List<Item> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("items", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Item(o.getString("name"), o.getString("uri"), o.optString("mime"), o.optLong("size"), o.optLong("time"))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    private fun remember(context: Context, item: Item) {
        if (Prefs(context).privateMode) return
        val items = listOf(item) + list(context).filter { it.uri != item.uri }
        store(context, items.take(MAX_ENTRIES))
    }

    @Synchronized
    fun forget(context: Context, item: Item, deleteFile: Boolean) {
        if (deleteFile) {
            try {
                context.contentResolver.delete(Uri.parse(item.uri), null, null)
            } catch (_: Exception) {
            }
        }
        store(context, list(context).filter { it.uri != item.uri })
    }

    /** Datei existiert noch (kann in einer Dateien-App gelöscht worden sein)? */
    fun exists(context: Context, item: Item): Boolean = try {
        context.contentResolver.query(Uri.parse(item.uri), arrayOf(MediaStore.Downloads._ID), null, null, null)?.use { it.count > 0 } ?: false
    } catch (_: Exception) {
        false
    }

    private fun store(context: Context, items: List<Item>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("name", it.name).put("uri", it.uri).put("mime", it.mime).put("size", it.size).put("time", it.time))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("items", arr.toString()).apply()
    }

    // ---------------- Hilfen ----------------

    fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024 * 1024 -> String.format(Locale.GERMANY, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
        bytes >= 1024L * 1024 -> String.format(Locale.GERMANY, "%.1f MB", bytes / (1024.0 * 1024))
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    private fun mimeOf(contentType: String?): String =
        contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.contains('/') }
            ?: "application/octet-stream"

    /** Dateiname aus Content-Disposition, sonst aus der Adresse – bereinigt. */
    private fun fileName(response: WebResponse, mime: String): String {
        val disposition = response.headers["Content-Disposition"].orEmpty()
        var name: String? = null
        Regex("filename\\*\\s*=\\s*([^']*)'[^']*'([^;]+)", RegexOption.IGNORE_CASE).find(disposition)?.let { m ->
            val charset = m.groupValues[1].ifBlank { "UTF-8" }
            name = try {
                URLDecoder.decode(m.groupValues[2].trim(), charset)
            } catch (_: Exception) {
                null
            }
        }
        if (name.isNullOrBlank()) {
            Regex("filename\\s*=\\s*\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)?.let { name = it.groupValues[1].trim() }
        }
        if (name.isNullOrBlank() && UrlUtils.isWebUrl(response.uri)) {
            name = Uri.parse(response.uri).lastPathSegment
        }
        var clean = (name ?: "")
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim().trimStart('.')
            .take(120)
        if (clean.isBlank()) clean = "download"
        if (!clean.contains('.')) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { clean += ".$it" }
        }
        return clean
    }

    private fun closeQuietly(response: WebResponse) {
        try {
            response.body?.close()
        } catch (_: IOException) {
        }
    }
}
