package de.wearinternet.browser

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale

/** Adresse oder Suchbegriff eingeben – per Tastatur, Sprache oder aus Lesezeichen/Verlauf. */
class UrlInputActivity : BaseActivity() {
    companion object {
        const val EXTRA_INITIAL = "initial"
        const val EXTRA_RESULT = "result"
    }

    private lateinit var scroll: ScrollView
    private lateinit var suggestions: LinearLayout

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) deliver(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val (scrollView, list) = Ui.scrollList(this)
        scroll = scrollView

        list.addHeader("Suchen oder Adresse")
        val field = Ui.editText(
            this,
            intent.getStringExtra(EXTRA_INITIAL),
            "Suchbegriff oder Adresse",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ).apply {
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            setOnEditorActionListener { v, actionId, event ->
                val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                    deliver(v.text.toString())
                    true
                } else {
                    false
                }
            }
        }
        list.addView(field)
        list.addChip("➜  Öffnen") { deliver(field.text.toString()) }
        list.addChip("🎤  Sprechen") { startSpeech() }

        suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(suggestions)
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                showSuggestions(s?.toString().orEmpty())
            }
        })
        showSuggestions("")
        setContentView(scrollView)
        // Tastatur sofort öffnen (spart einen Tipp aufs Feld); Vorschläge sieht man nach dem Schließen.
        field.requestFocus()
    }

    override fun rotaryTarget(): View = scroll

    private fun showSuggestions(query: String) {
        suggestions.removeAllViews()
        val q = query.trim().lowercase(Locale.getDefault())
        val pool = (Store.bookmarks(this).all() + Store.history(this).all()).distinctBy { it.url }
        val matches = if (q.isEmpty() || UrlUtils.isWebUrl(query.trim())) {
            Store.bookmarks(this).all().take(6)
        } else {
            pool.filter { it.url.lowercase(Locale.ROOT).contains(q) || it.title.lowercase(Locale.getDefault()).contains(q) }.take(6)
        }
        if (matches.isEmpty()) return
        suggestions.addHeader(if (q.isEmpty()) "Lesezeichen" else "Vorschläge")
        matches.forEach { e ->
            suggestions.addChip(e.title.ifBlank { UrlUtils.host(e.url) }, UrlUtils.host(e.url)) { deliver(e.url) }
        }
    }

    private fun startSpeech() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Suchbegriff oder Adresse")
        try {
            speech.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Ui.toast(this, "Spracheingabe ist auf dieser Uhr nicht verfügbar – bitte das Mikrofon der Tastatur nutzen")
        }
    }

    private fun deliver(text: String) {
        if (text.isBlank()) return
        setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, text.trim()))
        finish()
    }
}
