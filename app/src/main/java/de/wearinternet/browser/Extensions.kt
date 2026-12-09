package de.wearinternet.browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.annotation.MainThread
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/**
 * Verwaltung der Firefox-Erweiterungen (WebExtensions):
 *  - uBlock Origin ist fest eingebaut (wird beim ersten Start aus der App installiert, Signatur prüft Gecko).
 *  - Weitere, von Mozilla signierte Erweiterungen lassen sich von addons.mozilla.org nachinstallieren.
 *  - Popups, Optionsseiten und neue Tabs von Erweiterungen zeigt [ExtensionPageActivity] an.
 *  - Updates werden höchstens 1× täglich beim Start geprüft.
 */
object Extensions {
    const val UBLOCK_ID = "uBlock0@raymondhill.net"
    private const val UBLOCK_ASSET = "resource://android/assets/extensions/ublock_origin.xpi"
    private const val UBLOCK_AMO = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private lateinit var app: Context
    private var runtime: GeckoRuntime? = null
    private val controller: WebExtensionController? get() = runtime?.webExtensionController

    /** Installierte Erweiterungen (id → Erweiterung). */
    val installed = LinkedHashMap<String, WebExtension>()
    private val defaultActions = HashMap<String, WebExtension.Action>()
    private val tabActions = HashMap<String, WebExtension.Action>()
    private val listeners = LinkedHashSet<() -> Unit>()

    /** Erweiterungen, deren Installation die App selbst angestoßen hat (ohne Rückfrage bestätigen). */
    private var ublockInstallRunning = false
    private var lastInstallRequest = 0L
    private var popupId: Int? = null

    @MainThread
    fun init(context: Context, geckoRuntime: GeckoRuntime) {
        app = context.applicationContext
        runtime = geckoRuntime
        geckoRuntime.webExtensionController.setPromptDelegate(promptDelegate)
        geckoRuntime.webExtensionController.setAddonManagerDelegate(addonDelegate)
        refresh {
            ensureUblock()
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { listeners.toList().forEach { it() } }

    fun refresh(after: (() -> Unit)? = null) {
        val c = controller ?: return
        c.list().accept({ list ->
            installed.clear()
            list?.forEach { register(it) }
            changed()
            after?.invoke()
        }, { _ -> after?.invoke() })
    }

    private fun register(ext: WebExtension) {
        installed[ext.id] = ext
        ext.setActionDelegate(actionDelegate)
        ext.setTabDelegate(tabDelegate)
        MainTab.session?.let { attach(it, ext) }
    }

    private fun attach(session: GeckoSession, ext: WebExtension) {
        session.webExtensionController.setActionDelegate(ext, tabActionDelegate)
    }

    /** Wird beim Öffnen des Haupt-Tabs aufgerufen, damit Erweiterungen (z. B. Zähler von uBlock) den Tab kennen. */
    fun attachToSession(session: GeckoSession) {
        tabActions.clear()
        installed.values.forEach { attach(session, it) }
    }

    // ---------------- uBlock Origin ----------------

    private fun ensureUblock() {
        val existing = installed[UBLOCK_ID]
        if (existing != null) {
            if (!existing.metaData.allowedInPrivateBrowsing) {
                controller?.setAllowedInPrivateBrowsing(existing, true)?.accept({ it?.let(::register) }, { _ -> })
            }
            Prefs(app).ublockSetupDone = true
            return
        }
        if (ublockInstallRunning) return
        ublockInstallRunning = true
        install(UBLOCK_ASSET, onDone = { ok ->
            if (ok) {
                ublockInstallRunning = false
            } else {
                // Nicht mitgeliefert (oder beschädigt) → direkt von addons.mozilla.org.
                install(UBLOCK_AMO, onDone = { ublockInstallRunning = false })
            }
        })
    }

    // ---------------- Installieren / Verwalten ----------------

    /** Installation per Link (.xpi oder addons.mozilla.org). Nur https; die Signatur prüft Gecko. */
    fun installFromUrl(url: String, userInitiated: Boolean) {
        if (UrlUtils.scheme(url) != "https") {
            Ui.toast(app, "Erweiterungen nur über https installierbar")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (userInitiated && now - lastInstallRequest < 3000) return
        lastInstallRequest = now
        Ui.toast(app, "Erweiterung wird geladen …")
        install(url, onDone = null)
    }

    private fun install(uri: String, onDone: ((Boolean) -> Unit)?) {
        val c = controller ?: return
        c.install(uri).accept({ ext ->
            if (ext != null) {
                register(ext)
                if (ext.id != UBLOCK_ID) Ui.toast(app, "${ext.metaData.name ?: "Erweiterung"} installiert")
                else Prefs(app).ublockSetupDone = true
                changed()
            }
            onDone?.invoke(ext != null)
        }, { e ->
            val code = (e as? WebExtension.InstallException)?.code
            val msg = when (code) {
                WebExtension.InstallException.ErrorCodes.ERROR_USER_CANCELED -> null
                WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED -> "nicht von Mozilla signiert"
                WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE -> "nicht mit dieser Version kompatibel"
                WebExtension.InstallException.ErrorCodes.ERROR_NETWORK_FAILURE -> "Netzwerkfehler"
                WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE -> "Datei beschädigt"
                else -> "Fehler ${code ?: "?"}"
            }
            if (msg != null && uri != UBLOCK_ASSET) Ui.toast(app, "Installation fehlgeschlagen: $msg", long = true)
            onDone?.invoke(false)
        })
    }

    fun setEnabled(ext: WebExtension, enabled: Boolean) {
        val c = controller ?: return
        val result = if (enabled) c.enable(ext, WebExtensionController.EnableSource.USER)
        else c.disable(ext, WebExtensionController.EnableSource.USER)
        result.accept({ it?.let(::register); changed() }, { _ -> changed() })
    }

    fun setAllowedInPrivate(ext: WebExtension, allowed: Boolean) {
        controller?.setAllowedInPrivateBrowsing(ext, allowed)?.accept({ it?.let(::register); changed() }, { _ -> })
    }

    fun uninstall(ext: WebExtension) {
        if (ext.id == UBLOCK_ID) return // fest eingebaut – nur deaktivierbar
        controller?.uninstall(ext)?.accept({ _ ->
            installed.remove(ext.id)
            defaultActions.remove(ext.id)
            tabActions.remove(ext.id)
            changed()
        }, { _ -> Ui.toast(app, "Entfernen fehlgeschlagen") })
    }

    /** Prüft höchstens einmal am Tag (oder sofort bei [force]) auf neue Versionen. */
    fun checkUpdates(force: Boolean) {
        val c = controller ?: return
        val prefs = Prefs(app)
        val now = System.currentTimeMillis()
        if (!force && (installed.isEmpty() || now - prefs.lastExtensionUpdateCheck < DAY_MS)) return
        prefs.lastExtensionUpdateCheck = now
        installed.values.filter { !it.isBuiltIn }.forEach { ext ->
            c.update(ext).accept({ updated ->
                if (updated != null) {
                    register(updated)
                    changed()
                    if (force) Ui.toast(app, "${updated.metaData.name}: ${updated.metaData.version}")
                }
            }, { _ -> })
        }
        if (force) Ui.toast(app, "Suche nach Erweiterungs-Updates …")
    }

    // ---------------- Aktionen (Symbolleisten-Knöpfe der Erweiterungen) ----------------

    class ActionEntry(val extension: WebExtension, val action: WebExtension.Action)

    /** Aktionen aktiver Erweiterungen, mit tab-spezifischen Werten (z. B. Zähler) überlagert. */
    fun actions(): List<ActionEntry> = installed.values
        .filter { it.metaData.enabled }
        .mapNotNull { ext ->
            val def = defaultActions[ext.id]
            val tab = tabActions[ext.id]
            val action = when {
                tab != null && def != null -> tab.withDefault(def)
                else -> tab ?: def
            }
            action?.takeIf { it.enabled != false }?.let { ActionEntry(ext, it) }
        }

    private val actionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            if (session == null) defaultActions[extension.id] = action else tabActions[extension.id] = action
            changed()
        }

        override fun onTogglePopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? {
            val open = popupId
            if (open != null && PageSessions.get(open) != null) {
                PageSessions.requestClose(open)
                return null
            }
            return GeckoResult.fromValue(openPage(extension.metaData.name, ExtensionPageActivity.KIND_POPUP, null))
        }

        override fun onOpenPopup(extension: WebExtension, action: WebExtension.Action): GeckoResult<GeckoSession>? =
            GeckoResult.fromValue(openPage(extension.metaData.name, ExtensionPageActivity.KIND_POPUP, null))
    }

    private val tabActionDelegate = object : WebExtension.ActionDelegate {
        override fun onBrowserAction(extension: WebExtension, session: GeckoSession?, action: WebExtension.Action) {
            tabActions[extension.id] = action
            changed()
        }
    }

    private val tabDelegate = object : WebExtension.TabDelegate {
        override fun onNewTab(source: WebExtension, createDetails: WebExtension.CreateTabDetails): GeckoResult<GeckoSession>? {
            val url = createDetails.url
            if (url != null && UrlUtils.isWebUrl(url)) {
                // Normale Webseiten öffnen im Browser-Tab.
                MainTab.load(app, url)
                MainTab.bringToFront(app)
                return null
            }
            return GeckoResult.fromValue(openPage(source.metaData.name, ExtensionPageActivity.KIND_TAB, null))
        }

        override fun onOpenOptionsPage(source: WebExtension) {
            openOptions(source)
        }
    }

    fun openOptions(ext: WebExtension) {
        val url = ext.metaData.optionsPageUrl
        if (url.isNullOrEmpty()) {
            Ui.toast(app, "Diese Erweiterung hat keine Einstellungen")
            return
        }
        openPage(ext.metaData.name, ExtensionPageActivity.KIND_TAB, url)
    }

    /** Erzeugt eine geöffnete Sitzung für eine Erweiterungsseite und zeigt sie an. */
    private fun openPage(title: String?, kind: Int, loadUrl: String?): GeckoSession {
        val rt = runtime ?: Gecko.runtime(app)
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .useTrackingProtection(true)
                .suspendMediaWhenInactive(true)
                .build()
        )
        session.open(rt)
        installed.values.forEach { ext ->
            session.webExtensionController.setTabDelegate(ext, object : WebExtension.SessionTabDelegate {
                override fun onCloseTab(source: WebExtension?, session: GeckoSession): GeckoResult<AllowOrDeny>? {
                    PageSessions.findId(session)?.let { PageSessions.requestClose(it) }
                    return GeckoResult.allow()
                }
            })
        }
        val id = PageSessions.put(session, title ?: "Erweiterung", kind)
        if (kind == ExtensionPageActivity.KIND_POPUP) popupId = id
        if (loadUrl != null) session.loadUri(loadUrl)
        val host: Context = ActivityTracker.current ?: app
        val intent = Intent(host, ExtensionPageActivity::class.java).putExtra(ExtensionPageActivity.EXTRA_ID, id)
        if (host !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        host.startActivity(intent)
        return session
    }

    // ---------------- Berechtigungsabfragen ----------------

    private fun describe(permissions: Array<String>, origins: Array<String>): String {
        val parts = ArrayList<String>()
        if (origins.any { it == "<all_urls>" || it.startsWith("*://*/") || it == "*://*/*" }) {
            parts.add("• Daten auf allen Websites lesen und ändern")
        } else if (origins.isNotEmpty()) {
            parts.add("• Zugriff auf: " + origins.take(5).joinToString(", ") + if (origins.size > 5) " …" else "")
        }
        permissions.take(12).forEach { parts.add("• $it") }
        return if (parts.isEmpty()) "Keine besonderen Berechtigungen." else parts.joinToString("\n")
    }

    private fun ask(title: String, message: String, yes: String, onResult: (Boolean) -> Unit) {
        val activity = ActivityTracker.current
        if (activity == null) {
            onResult(false)
            return
        }
        var answered = false
        Ui.dialog(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> answered = true; onResult(true) }
            .setNegativeButton("Abbrechen") { _, _ -> answered = true; onResult(false) }
            .setOnDismissListener { if (!answered) { answered = true; onResult(false) } }
            .show()
    }

    private val promptDelegate = object : WebExtensionController.PromptDelegate {
        override fun onInstallPromptRequest(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<WebExtension.PermissionPromptResponse>? {
            if (extension.id == UBLOCK_ID && ublockInstallRunning) {
                // Fest eingebauter Werbeblocker: ohne Rückfrage, auch für den privaten Modus, ohne Datenweitergabe.
                return GeckoResult.fromValue(WebExtension.PermissionPromptResponse(true, true, false))
            }
            val result = GeckoResult<WebExtension.PermissionPromptResponse>()
            val name = extension.metaData.name ?: extension.id
            ask(
                "„$name“ hinzufügen?",
                describe(permissions, origins) + "\n\nNur Erweiterungen installieren, denen du vertraust.",
                "Hinzufügen",
            ) { ok ->
                // Keine Weitergabe technischer Daten an den Entwickler; privater Modus bleibt standardmäßig aus.
                result.complete(WebExtension.PermissionPromptResponse(ok, false, false))
            }
            return result
        }

        override fun onUpdatePrompt(
            extension: WebExtension,
            newPermissions: Array<String>,
            newOrigins: Array<String>,
            newDataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny>? {
            if (newPermissions.isEmpty() && newOrigins.isEmpty() && newDataCollectionPermissions.isEmpty()) {
                return GeckoResult.allow()
            }
            val result = GeckoResult<AllowOrDeny>()
            ask(
                "Update für „${extension.metaData.name ?: extension.id}“",
                "Das Update möchte neue Berechtigungen:\n" + describe(newPermissions, newOrigins),
                "Erlauben",
            ) { ok -> result.complete(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
            return result
        }

        override fun onOptionalPrompt(
            extension: WebExtension,
            permissions: Array<String>,
            origins: Array<String>,
            dataCollectionPermissions: Array<String>,
        ): GeckoResult<AllowOrDeny>? {
            val result = GeckoResult<AllowOrDeny>()
            ask(
                "„${extension.metaData.name ?: extension.id}“ möchte mehr Rechte",
                describe(permissions, origins),
                "Erlauben",
            ) { ok -> result.complete(if (ok) AllowOrDeny.ALLOW else AllowOrDeny.DENY) }
            return result
        }
    }

    private val addonDelegate = object : WebExtensionController.AddonManagerDelegate {
        override fun onInstalled(extension: WebExtension) {
            register(extension)
            changed()
        }

        override fun onUninstalled(extension: WebExtension) {
            installed.remove(extension.id)
            changed()
        }

        override fun onEnabled(extension: WebExtension) {
            register(extension)
            changed()
        }

        override fun onDisabled(extension: WebExtension) {
            register(extension)
            changed()
        }
    }
}
