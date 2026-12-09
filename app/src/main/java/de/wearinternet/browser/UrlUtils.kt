package de.wearinternet.browser

import android.net.Uri
import java.util.Locale

object UrlUtils {
    private const val MAX_URL_LENGTH = 8192

    private val DOMAIN_LIKE = Regex(
        "^(localhost|(\\d{1,3}\\.){3}\\d{1,3}|\\[[0-9a-f:]+]|([\\p{L}\\p{N}-]+\\.)+[\\p{L}][\\p{L}\\p{N}-]{1,62})(:\\d{1,5})?([/?#].*)?$",
        RegexOption.IGNORE_CASE,
    )

    fun scheme(uri: String?): String {
        if (uri == null) return ""
        val idx = uri.indexOf(':')
        if (idx <= 0 || idx > 32) return ""
        return uri.substring(0, idx).lowercase(Locale.ROOT)
    }

    /** Echte Web-Adresse (http/https mit Host)? */
    fun isWebUrl(uri: String?): Boolean {
        if (uri == null || uri.length > MAX_URL_LENGTH) return false
        val s = scheme(uri)
        if (s != "http" && s != "https") return false
        return !Uri.parse(uri).host.isNullOrEmpty()
    }

    /** Adressen von außen (andere Apps): nur http/https, alles andere wird verworfen. */
    fun fromExternal(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        return trimmed.takeIf { isWebUrl(it) }
    }

    /** Eingabe aus dem Adressfeld → ladbare Adresse oder Suchanfrage. */
    fun fromUserInput(input: String, prefs: Prefs): String? {
        val text = input.trim()
        if (text.isEmpty() || text.length > MAX_URL_LENGTH) return null
        if (!text.any { it.isWhitespace() }) {
            val s = scheme(text)
            if (s == "http" || s == "https") return text.takeIf { isWebUrl(it) } ?: search(text, prefs)
            if (s.isEmpty() || !text.contains("://")) {
                if (DOMAIN_LIKE.matches(text)) {
                    val candidate = "https://$text"
                    if (isWebUrl(candidate)) return candidate
                }
            }
        }
        return search(text, prefs)
    }

    fun search(query: String, prefs: Prefs): String =
        SearchEngines.byId(prefs.searchEngine).template.replace("%s", Uri.encode(query))

    fun host(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        return Uri.parse(url).host?.removePrefix("www.") ?: url
    }

    /** Pfad endet auf .xpi (Firefox-Erweiterung)? */
    fun isXpi(url: String?): Boolean {
        if (url == null) return false
        val path = Uri.parse(url).path ?: return false
        return path.lowercase(Locale.ROOT).endsWith(".xpi")
    }
}
