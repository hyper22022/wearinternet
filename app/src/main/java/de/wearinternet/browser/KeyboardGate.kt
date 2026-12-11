package de.wearinternet.browser

import android.content.Context
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import org.mozilla.geckoview.GeckoSession

/**
 * Option "Tastatur erst beim 2. Tipp": Der erste Tipp in ein Eingabefeld wählt es nur aus –
 * so bleiben Auswahllisten sichtbar, die Erweiterungen wie Bitwarden am Feld einblenden (die
 * Uhren-Tastatur verdeckt sonst den ganzen Bildschirm). Ein weiterer Tipp ins Feld öffnet die
 * Tastatur (Gecko meldet ihn als "Tastatur öffnen" für das bereits gewählte Feld).
 *
 * Umsetzung: Wir schalten uns vor Geckos Standard-Tastaturbehandlung und lassen nur die erste
 * Tastatur-Anforderung nach einem Feldwechsel aus. Alles andere wird unverändert weitergereicht.
 */
class KeyboardGate private constructor(
    private val context: Context,
    private val inner: GeckoSession.TextInputDelegate,
) : GeckoSession.TextInputDelegate {

    companion object {
        /** Einmal pro Sitzung einsetzen (vor dem ersten Laden). */
        fun install(context: Context, session: GeckoSession) {
            val input = session.textInput
            val current = input.getDelegate()
            if (current is KeyboardGate) return
            input.setDelegate(KeyboardGate(context.applicationContext, current))
        }
    }

    private var holdNext = false

    override fun restartInput(session: GeckoSession, reason: Int) {
        when (reason) {
            GeckoSession.TextInputDelegate.RESTART_REASON_FOCUS -> holdNext = Prefs(context).keyboardOnSecondTap
            GeckoSession.TextInputDelegate.RESTART_REASON_BLUR -> holdNext = false
        }
        inner.restartInput(session, reason)
    }

    override fun showSoftInput(session: GeckoSession) {
        if (holdNext) {
            holdNext = false
            return
        }
        inner.showSoftInput(session)
    }

    override fun hideSoftInput(session: GeckoSession) {
        inner.hideSoftInput(session)
    }

    override fun updateSelection(
        session: GeckoSession,
        selStart: Int,
        selEnd: Int,
        compositionStart: Int,
        compositionEnd: Int,
    ) {
        inner.updateSelection(session, selStart, selEnd, compositionStart, compositionEnd)
    }

    override fun updateExtractedText(session: GeckoSession, request: ExtractedTextRequest, text: ExtractedText) {
        inner.updateExtractedText(session, request, text)
    }

    override fun updateCursorAnchorInfo(session: GeckoSession, info: CursorAnchorInfo) {
        inner.updateCursorAnchorInfo(session, info)
    }
}
