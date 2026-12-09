package de.wearinternet.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AlertPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.AuthPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BasePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.BeforeUnloadPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ButtonPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ColorPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.FilePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PopupPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptInstanceDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse
import org.mozilla.geckoview.GeckoSession.PromptDelegate.RepostConfirmPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.TextPrompt
import org.mozilla.geckoview.WebResponse
import java.io.IOException

/**
 * Sicherheitsregeln für Seitenaufrufe (gilt für den Haupt-Tab und Erweiterungsseiten).
 * Erlaubt sind nur Web-Adressen und die internen Schemata, die Gecko selbst braucht.
 * Externe App-Links (intent:, tel:, market: …), Dateien und interne Ressourcen werden blockiert.
 */
object WebPolicy {
    fun check(context: Context, request: LoadRequest): GeckoResult<AllowOrDeny> {
        val uri = request.uri
        return when (UrlUtils.scheme(uri)) {
            "http", "https" -> {
                if (UrlUtils.isXpi(uri) && !request.isRedirect && (request.hasUserGesture || request.isDirectNavigation)) {
                    // Firefox-Erweiterung → eigener, abgesicherter Installationsablauf.
                    Extensions.installFromUrl(uri, userInitiated = true)
                    GeckoResult.deny()
                } else {
                    GeckoResult.allow()
                }
            }
            "about" -> if (uri == "about:blank" || uri == "about:srcdoc") GeckoResult.allow() else GeckoResult.deny()
            "data", "blob", "moz-extension" -> GeckoResult.allow()
            else -> {
                if (request.hasUserGesture) Ui.toast(context, "Dieser Link-Typ wird nicht unterstützt")
                GeckoResult.deny()
            }
        }
    }
}

/** Webseiten bekommen keine Geräteberechtigungen (Kamera, Mikrofon, Standort, Benachrichtigungen, Autoplay …). */
object DenyPermissions : GeckoSession.PermissionDelegate {
    override fun onAndroidPermissionsRequest(
        session: GeckoSession,
        permissions: Array<out String>?,
        callback: GeckoSession.PermissionDelegate.Callback,
    ) {
        callback.reject()
    }

    override fun onContentPermissionRequest(session: GeckoSession, perm: ContentPermission): GeckoResult<Int>? =
        GeckoResult.fromValue(ContentPermission.VALUE_DENY)

    override fun onMediaPermissionRequest(
        session: GeckoSession,
        uri: String,
        video: Array<out MediaSource>?,
        audio: Array<out MediaSource>?,
        callback: GeckoSession.PermissionDelegate.MediaCallback,
    ) {
        callback.reject()
    }
}

/** Downloads: auf der Uhr nicht sinnvoll – außer Firefox-Erweiterungen (.xpi). */
object Downloads {
    fun handle(context: Context, response: WebResponse) {
        val type = response.headers["Content-Type"] ?: response.headers["content-type"]
        try {
            response.body?.close()
        } catch (_: IOException) {
        }
        if (UrlUtils.isXpi(response.uri) || type?.startsWith("application/x-xpinstall") == true) {
            Extensions.installFromUrl(response.uri, userInitiated = true)
            return
        }
        Ui.toast(context, "Downloads werden auf der Uhr nicht unterstützt")
    }
}

/** Dialoge für Webseiten-Abfragen (alert, confirm, prompt, Auswahllisten, Anmeldung …). */
object Prompts : PromptDelegate {

    private fun <P : BasePrompt> show(
        prompt: P,
        build: (Activity, (PromptResponse) -> Unit) -> AlertDialog.Builder?,
    ): GeckoResult<PromptResponse> {
        val activity = ActivityTracker.current ?: return GeckoResult.fromValue(prompt.dismiss())
        val result = GeckoResult<PromptResponse>()
        var finished = false
        val finish: (PromptResponse) -> Unit = { response ->
            if (!finished) {
                finished = true
                result.complete(response)
            }
        }
        val builder = build(activity, finish) ?: return GeckoResult.fromValue(prompt.dismiss())
        val dialog = builder.create()
        dialog.setOnDismissListener { if (!finished) finish(prompt.dismiss()) }
        prompt.setDelegate(object : PromptInstanceDelegate {
            override fun onPromptDismiss(dismissed: BasePrompt) {
                // Die Seite hat die Abfrage selbst beendet (z. B. Navigation).
                finished = true
                dialog.dismiss()
            }
        })
        dialog.show()
        return result
    }

    private fun titleOf(title: String?) = if (title.isNullOrBlank()) "Webseite" else title

    private fun box(activity: Activity, vararg views: View): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val p = Ui.dp(activity, 12f)
        setPadding(p, 0, p, 0)
        views.forEach { addView(it) }
    }

    override fun onAlertPrompt(session: GeckoSession, prompt: AlertPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            Ui.dialog(act)
                .setTitle(titleOf(prompt.title))
                .setMessage(prompt.message)
                .setPositiveButton("OK") { _, _ -> done(prompt.dismiss()) }
        }

    override fun onButtonPrompt(session: GeckoSession, prompt: ButtonPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            Ui.dialog(act)
                .setTitle(titleOf(prompt.title))
                .setMessage(prompt.message)
                .setPositiveButton("OK") { _, _ -> done(prompt.confirm(ButtonPrompt.Type.POSITIVE)) }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.confirm(ButtonPrompt.Type.NEGATIVE)) }
        }

    override fun onTextPrompt(session: GeckoSession, prompt: TextPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            val field = Ui.editText(act, prompt.defaultValue, null)
            Ui.dialog(act)
                .setTitle(titleOf(prompt.title))
                .setMessage(prompt.message)
                .setView(box(act, field))
                .setPositiveButton("OK") { _, _ -> done(prompt.confirm(field.text.toString())) }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.dismiss()) }
        }

    override fun onAuthPrompt(session: GeckoSession, prompt: AuthPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            val options = prompt.authOptions
            val onlyPassword = (options.flags and AuthPrompt.AuthOptions.Flags.ONLY_PASSWORD) != 0
            val user = Ui.editText(act, options.username, "Benutzername")
            val pass = Ui.editText(
                act, options.password, "Passwort",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            )
            val content = if (onlyPassword) box(act, pass) else box(act, user, pass)
            Ui.dialog(act)
                .setTitle(titleOf(prompt.title))
                .setMessage(prompt.message)
                .setView(content)
                .setPositiveButton("Anmelden") { _, _ ->
                    done(
                        if (onlyPassword) prompt.confirm(pass.text.toString())
                        else prompt.confirm(user.text.toString(), pass.text.toString())
                    )
                }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.dismiss()) }
        }

    override fun onChoicePrompt(session: GeckoSession, prompt: ChoicePrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            val flat = ArrayList<ChoicePrompt.Choice>()
            fun collect(items: Array<ChoicePrompt.Choice>?) {
                items?.forEach { c ->
                    val children = c.items
                    when {
                        c.separator -> Unit
                        children != null -> collect(children)
                        !c.disabled -> flat.add(c)
                    }
                }
            }
            collect(prompt.choices)
            if (flat.isEmpty()) return@show null
            val labels = flat.map { it.label }.toTypedArray()
            val builder = Ui.dialog(act).setTitle(
                if (!prompt.title.isNullOrBlank()) prompt.title else prompt.message ?: "Auswählen"
            )
            if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
                val checked = BooleanArray(flat.size) { flat[it].selected }
                builder.setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                builder.setPositiveButton("OK") { _, _ ->
                    val ids = flat.filterIndexed { i, _ -> checked[i] }.map { it.id }.toTypedArray()
                    done(prompt.confirm(ids))
                }
                builder.setNegativeButton("Abbrechen") { _, _ -> done(prompt.dismiss()) }
            } else {
                val selected = flat.indexOfFirst { it.selected }
                builder.setSingleChoiceItems(labels, selected) { dialog, which ->
                    done(prompt.confirm(flat[which]))
                    dialog.dismiss()
                }
            }
            builder
        }

    override fun onColorPrompt(session: GeckoSession, prompt: ColorPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            val colors = listOf(
                "#000000" to "Schwarz", "#FFFFFF" to "Weiß", "#808080" to "Grau", "#FF0000" to "Rot",
                "#FF8000" to "Orange", "#FFFF00" to "Gelb", "#00C000" to "Grün", "#00C0C0" to "Türkis",
                "#0060FF" to "Blau", "#8000FF" to "Lila", "#FF00FF" to "Pink", "#804000" to "Braun",
            )
            Ui.dialog(act)
                .setTitle("Farbe wählen")
                .setItems(colors.map { it.second }.toTypedArray()) { _, i -> done(prompt.confirm(colors[i].first)) }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.dismiss()) }
        }

    override fun onDateTimePrompt(session: GeckoSession, prompt: DateTimePrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            val hint = when (prompt.type) {
                DateTimePrompt.Type.DATE -> "JJJJ-MM-TT"
                DateTimePrompt.Type.MONTH -> "JJJJ-MM"
                DateTimePrompt.Type.WEEK -> "JJJJ-Www"
                DateTimePrompt.Type.TIME -> "HH:MM"
                DateTimePrompt.Type.DATETIME_LOCAL -> "JJJJ-MM-TTTHH:MM"
                else -> ""
            }
            val field = Ui.editText(act, prompt.defaultValue, hint)
            Ui.dialog(act)
                .setTitle(if (prompt.title.isNullOrBlank()) "Datum/Zeit ($hint)" else prompt.title)
                .setView(box(act, field))
                .setPositiveButton("OK") { _, _ -> done(prompt.confirm(field.text.toString().trim())) }
                .setNeutralButton("Leeren") { _, _ -> done(prompt.confirm("")) }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.dismiss()) }
        }

    override fun onPopupPrompt(session: GeckoSession, prompt: PopupPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            Ui.dialog(act)
                .setTitle("Pop-up zulassen?")
                .setMessage(UrlUtils.host(prompt.targetUri).ifEmpty { "Die Seite möchte ein neues Fenster öffnen." })
                .setPositiveButton("Zulassen") { _, _ -> done(prompt.confirm(AllowOrDeny.ALLOW)) }
                .setNegativeButton("Blockieren") { _, _ -> done(prompt.confirm(AllowOrDeny.DENY)) }
        }

    override fun onBeforeUnloadPrompt(session: GeckoSession, prompt: BeforeUnloadPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            Ui.dialog(act)
                .setTitle("Seite verlassen?")
                .setMessage("Eingaben auf dieser Seite gehen evtl. verloren.")
                .setPositiveButton("Verlassen") { _, _ -> done(prompt.confirm(AllowOrDeny.ALLOW)) }
                .setNegativeButton("Bleiben") { _, _ -> done(prompt.confirm(AllowOrDeny.DENY)) }
        }

    override fun onRepostConfirmPrompt(session: GeckoSession, prompt: RepostConfirmPrompt): GeckoResult<PromptResponse>? =
        show(prompt) { act, done ->
            Ui.dialog(act)
                .setTitle("Formular erneut senden?")
                .setMessage("Die Daten werden noch einmal übertragen.")
                .setPositiveButton("Senden") { _, _ -> done(prompt.confirm(AllowOrDeny.ALLOW)) }
                .setNegativeButton("Abbrechen") { _, _ -> done(prompt.confirm(AllowOrDeny.DENY)) }
        }

    override fun onFilePrompt(session: GeckoSession, prompt: FilePrompt): GeckoResult<PromptResponse>? {
        ActivityTracker.current?.let { Ui.toast(it, "Datei-Upload ist auf der Uhr nicht möglich") }
        return GeckoResult.fromValue(prompt.dismiss())
    }
}
