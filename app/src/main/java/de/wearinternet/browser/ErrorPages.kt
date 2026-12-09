package de.wearinternet.browser

import android.text.TextUtils
import android.util.Base64
import org.mozilla.geckoview.WebRequestError

/** Kompakte, dunkle Fehlerseiten für die Uhr. */
object ErrorPages {

    fun create(uri: String?, error: WebRequestError): String {
        var retry = true
        var httpsOnly = false
        val (title, text) = when (error.code) {
            WebRequestError.ERROR_HTTPS_ONLY -> {
                httpsOnly = true
                "Keine sichere Verbindung" to
                    "Diese Seite bietet kein HTTPS an. Im Nur-HTTPS-Modus wird sie deshalb nicht geladen."
            }
            WebRequestError.ERROR_UNKNOWN_HOST -> "Seite nicht gefunden" to "Die Adresse existiert nicht oder ist falsch geschrieben."
            WebRequestError.ERROR_OFFLINE -> "Offline" to "Die Uhr hat gerade keine Internetverbindung."
            WebRequestError.ERROR_NET_TIMEOUT -> "Zeitüberschreitung" to "Der Server antwortet nicht rechtzeitig."
            WebRequestError.ERROR_CONNECTION_REFUSED -> "Verbindung abgelehnt" to "Der Server hat die Verbindung abgelehnt."
            WebRequestError.ERROR_NET_INTERRUPT, WebRequestError.ERROR_NET_RESET ->
                "Verbindung unterbrochen" to "Die Verbindung wurde während des Ladens getrennt."
            WebRequestError.ERROR_REDIRECT_LOOP -> "Weiterleitungsschleife" to "Die Seite leitet endlos weiter."
            WebRequestError.ERROR_SECURITY_BAD_CERT, WebRequestError.ERROR_SECURITY_SSL, WebRequestError.ERROR_BAD_HSTS_CERT -> {
                retry = false
                "Unsichere Verbindung" to
                    "Das Zertifikat der Seite ist ungültig. Zu deinem Schutz wird sie nicht geladen."
            }
            WebRequestError.ERROR_SAFEBROWSING_MALWARE_URI,
            WebRequestError.ERROR_SAFEBROWSING_UNWANTED_URI,
            WebRequestError.ERROR_SAFEBROWSING_HARMFUL_URI,
            WebRequestError.ERROR_SAFEBROWSING_PHISHING_URI -> {
                retry = false
                "Gefährliche Seite blockiert" to
                    "Diese Seite ist als betrügerisch oder schädlich gemeldet und wurde blockiert."
            }
            WebRequestError.ERROR_PORT_BLOCKED -> {
                retry = false
                "Port gesperrt" to "Diese Adresse nutzt einen aus Sicherheitsgründen gesperrten Port."
            }
            WebRequestError.ERROR_UNSAFE_CONTENT_TYPE -> {
                retry = false
                "Inhalt blockiert" to "Die Seite liefert einen unsicheren Inhaltstyp."
            }
            WebRequestError.ERROR_CONTENT_CRASHED -> "Seite abgestürzt" to "Der Seiteninhalt ist abgestürzt."
            WebRequestError.ERROR_MALFORMED_URI, WebRequestError.ERROR_UNKNOWN_PROTOCOL ->
                "Ungültige Adresse" to "Diese Adresse kann nicht geöffnet werden."
            else -> "Seite nicht erreichbar" to "Beim Laden ist ein Fehler aufgetreten (Code ${error.code})."
        }

        val safeUri = TextUtils.htmlEncode((uri ?: "").take(300))
        val buttons = buildString {
            if (retry) append("<button id=\"retry\">Erneut versuchen</button>")
            if (httpsOnly) append("<button id=\"http\" class=\"secondary\">Trotzdem unverschlüsselt laden</button>")
        }
        val html = """
            <!DOCTYPE html><html lang="de"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>${TextUtils.htmlEncode(title)}</title>
            <style>
            html,body{margin:0;background:#000;color:#fff;font:15px/1.35 sans-serif}
            main{padding:22% 12% 26%;text-align:center}
            h1{font-size:17px;color:#ff8a3d;margin:0 0 8px}
            p{margin:0 0 10px;color:#cfd6dc}
            .u{font-size:11px;color:#8a949c;word-break:break-all}
            button{display:block;width:100%;margin:8px 0;padding:11px;border:0;border-radius:22px;background:#24282c;color:#fff;font-size:14px}
            button.secondary{background:#3a2414}
            </style></head><body><main>
            <h1>${TextUtils.htmlEncode(title)}</h1>
            <p>${TextUtils.htmlEncode(text)}</p>
            <p class="u">$safeUri</p>
            $buttons
            </main>
            <script>
            var r=document.getElementById('retry');if(r){r.onclick=function(){location.reload();};}
            var h=document.getElementById('http');if(h){h.onclick=function(){
              if(confirm('Seite ohne Verschlüsselung laden? Andere im Netzwerk können mitlesen.')){document.reloadWithHttpsOnlyException();}
            };}
            </script></body></html>
        """.trimIndent()
        return "data:text/html;charset=utf-8;base64," + Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }
}
