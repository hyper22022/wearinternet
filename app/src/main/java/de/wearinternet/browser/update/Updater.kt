package de.wearinternet.browser.update

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import de.wearinternet.browser.ActivityTracker
import de.wearinternet.browser.BuildConfig
import de.wearinternet.browser.MainTab
import de.wearinternet.browser.Prefs
import de.wearinternet.browser.Ui
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Eingebauter Updater (nur GitHub-Variante).
 *
 * Automatisch (Standard): Ein Hintergrund-Job ([UpdateJobService]) läuft, wenn die Uhr lädt und im
 * WLAN ist. Er liest update.json aus dem neuesten GitHub-Release, lädt die passende APK (abgebrochene
 * Downloads werden fortgesetzt), prüft SHA-256, Paketname, Version und Signatur und installiert sie
 * ohne Nachfrage – aber nie, während die App sichtbar ist. Dann geschieht es, sobald du sie verlässt.
 *
 * Erlaubt Android das stille Update nicht, bleibt die geprüfte APK liegen und das Menü bietet
 * "Update auf …" an (Installation mit Bestätigung).
 */
object Updater {
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_JSON_BYTES = 64 * 1024
    private const val MAX_APK_BYTES = 400L * 1024 * 1024
    private const val HIDDEN_DELAY_MS = 3000L
    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
    private val SAFE_NAME = Regex("^[A-Za-z0-9._-]{1,128}$")

    /** Alle Netzwerk- und Dateiarbeit läuft nacheinander auf diesem einen Thread. */
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var installing = false
    @Volatile private var backgroundBusy = false
    @Volatile private var lastAutoCommit = 0L
    @Volatile private var cached: Info? = null

    private class Info(
        val versionCode: Int,
        val versionName: String,
        val tag: String,
        val apkName: String,
        val sha256: String,
        val size: Long,
    )

    /** Der Hintergrund-Job wurde vom System angehalten (z. B. Ladekabel gezogen) – später weiter. */
    class Stopped : Exception("angehalten")

    fun isConfigured(): Boolean =
        BuildConfig.UPDATER_ENABLED && !BuildConfig.DEBUG && BuildConfig.UPDATE_REPO.isNotEmpty()

    /** Stilles Installieren ist erst ab Android 12 möglich. */
    private val silentPossible: Boolean get() = Build.VERSION.SDK_INT >= 31

    /** Versionsname eines verfügbaren Updates oder null. */
    fun availableUpdateName(context: Context): String? {
        if (!isConfigured()) return null
        val prefs = Prefs(context)
        if (prefs.availableVersionCode <= BuildConfig.VERSION_CODE) return null
        return prefs.availableVersionName.ifEmpty { prefs.availableVersionCode.toString() }
    }

    /** true, wenn das verfügbare Update automatisch installiert wird (kein Tippen nötig). */
    fun willInstallAutomatically(context: Context): Boolean {
        val prefs = Prefs(context)
        return isConfigured() && silentPossible && prefs.autoInstallUpdates &&
            prefs.autoInstallFailedCode != prefs.availableVersionCode
    }

    /** Beim Start der App: Hinweis nach einem Update, alte Update-Dateien aufräumen. */
    fun afterStart(context: Context) {
        val app = context.applicationContext
        val prefs = Prefs(app)
        val seen = prefs.lastSeenVersionCode
        if (seen != 0 && seen < BuildConfig.VERSION_CODE) Ui.toast(app, "WearInternet ist jetzt auf Version ${BuildConfig.VERSION_NAME}")
        prefs.lastSeenVersionCode = BuildConfig.VERSION_CODE
        if (prefs.readyUpdateCode != 0 && prefs.readyUpdateCode <= BuildConfig.VERSION_CODE) {
            prefs.readyUpdateCode = 0
            prefs.readyUpdateFile = ""
            io.execute { File(app.cacheDir, "update").deleteRecursively() }
        }
        if (prefs.availableVersionCode in 1..BuildConfig.VERSION_CODE) prefs.availableVersionCode = 0
    }

    // ---------------- Prüfen beim Öffnen (leicht, jedes Netz) ----------------

    fun checkInBackground(context: Context, force: Boolean, onDone: (Boolean) -> Unit) {
        if (!isConfigured() || checking) return
        val app = context.applicationContext
        val prefs = Prefs(app)
        val now = System.currentTimeMillis()
        if (!force && (!prefs.autoUpdateCheck || now - prefs.lastUpdateCheck < DAY_MS)) return
        checking = true
        prefs.lastUpdateCheck = now
        io.execute {
            val info = try {
                fetchInfo(null)
            } catch (_: Exception) {
                null
            }
            main.post {
                checking = false
                if (info != null && info.versionCode > BuildConfig.VERSION_CODE) {
                    cached = info
                    val isNew = prefs.availableVersionCode != info.versionCode
                    prefs.availableVersionCode = info.versionCode
                    prefs.availableVersionName = info.versionName
                    val auto = willInstallAutomatically(app)
                    if (auto) AutoUpdate.scheduleSoon(app)
                    if (isNew && !force) {
                        Ui.toast(
                            app,
                            if (auto) "Update ${info.versionName} kommt automatisch (beim Laden im WLAN)"
                            else "Update ${info.versionName} verfügbar (im Menü)",
                        )
                    }
                    onDone(true)
                } else {
                    if (info != null) prefs.availableVersionCode = 0
                    onDone(false)
                }
            }
        }
    }

    // ---------------- Automatisch (Hintergrund-Job) ----------------

    /**
     * Wird vom Hintergrund-Job aufgerufen (Uhr lädt, WLAN). [done] erhält, ob der Job später
     * wiederholt werden soll (nur wenn das System ihn angehalten hat).
     */
    fun runAutomatic(context: Context, network: Network?, stopped: () -> Boolean, done: (reschedule: Boolean) -> Unit) {
        val app = context.applicationContext
        io.execute {
            backgroundBusy = true
            val reschedule = try {
                automaticStep(app, network, stopped)
                false
            } catch (_: Stopped) {
                true
            } catch (_: Exception) {
                false // Netz- oder Serverfehler: beim nächsten regulären Lauf erneut
            } finally {
                backgroundBusy = false
            }
            done(reschedule)
        }
    }

    private fun automaticStep(app: Context, network: Network?, stopped: () -> Boolean) {
        val prefs = Prefs(app)
        if (!isConfigured() || !prefs.autoUpdateCheck) return
        val info = fetchInfo(network) ?: return
        prefs.lastUpdateCheck = System.currentTimeMillis()
        if (info.versionCode <= BuildConfig.VERSION_CODE) {
            prefs.availableVersionCode = 0
            return
        }
        cached = info
        prefs.availableVersionCode = info.versionCode
        prefs.availableVersionName = info.versionName
        if (!prefs.autoInstallUpdates) return
        // Auch ohne stilles Installieren schon laden: Dann geht es per Menü sofort, ohne Warten.
        readyFile(app, info) ?: prepare(app, info, network, stopped, null)
        commitAutomaticallyIfHidden(app)
    }

    /** Die App wurde verlassen: Ein fertig geladenes Update jetzt installieren (nach kurzer Pause). */
    fun onAppHidden(context: Context) {
        if (!isConfigured() || !silentPossible) return
        val app = context.applicationContext
        if (Prefs(app).readyUpdateCode <= BuildConfig.VERSION_CODE) return
        main.postDelayed({
            if (!ActivityTracker.visible) io.execute { commitAutomaticallyIfHidden(app) }
        }, HIDDEN_DELAY_MS)
    }

    private fun commitAutomaticallyIfHidden(app: Context) {
        val prefs = Prefs(app)
        if (!silentPossible || !prefs.autoInstallUpdates) return
        val code = prefs.readyUpdateCode
        val file = readyFile(app) ?: return
        if (prefs.autoInstallFailedCode == code) return // Android erlaubt es nicht still → bleibt im Menü
        if (ActivityTracker.visible || installing) return
        val now = System.currentTimeMillis()
        if (now - lastAutoCommit < 120_000) return // läuft bereits
        lastAutoCommit = now
        saveBrowserState()
        commit(app, file, code, auto = true)
    }

    // ---------------- Von Hand (Menü / Einstellungen) ----------------

    fun install(activity: Activity) {
        if (!isConfigured() || installing) return
        if (backgroundBusy) {
            Ui.toast(activity, "Das Update wird gerade im Hintergrund geladen …")
            return
        }
        if (!silentPossible && !activity.packageManager.canRequestPackageInstalls()) {
            askInstallPermission(activity)
            return
        }
        installing = true
        val app = activity.applicationContext
        val progress = Ui.dialog(activity)
            .setTitle("Update")
            .setMessage("Wird vorbereitet …")
            .setCancelable(false)
            .show()
        io.execute {
            val result = runCatching {
                val info = cached ?: fetchInfo(null) ?: error("Kein passendes Update gefunden")
                check(info.versionCode > BuildConfig.VERSION_CODE) { "Die App ist bereits aktuell" }
                val mb = if (info.size > 0) " von ${info.size / (1024 * 1024)} MB" else ""
                val file = readyFile(app, info) ?: prepare(app, info, null, { false }) { pct ->
                    main.post { progress.setMessage(if (pct >= 100) "Wird geprüft …" else "Wird geladen … $pct %$mb") }
                }
                main.post { progress.setMessage("Wird installiert …") }
                saveBrowserState()
                commit(app, file, info.versionCode, auto = false)
            }
            main.post {
                installing = false
                if (progress.isShowing) progress.dismiss()
                result.exceptionOrNull()?.let { e ->
                    if (!activity.isFinishing && !activity.isDestroyed) showFallback(activity, e.message)
                    else Ui.toast(app, "Update fehlgeschlagen: ${e.message}", long = true)
                }
            }
        }
    }

    private fun askInstallPermission(activity: Activity) {
        Ui.dialog(activity)
            .setTitle("Erlaubnis nötig")
            .setMessage("Bitte erlauben, dass WearInternet Updates installieren darf („Unbekannte Apps installieren“).")
            .setPositiveButton("Öffnen") { _, _ ->
                try {
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))
                    )
                } catch (_: ActivityNotFoundException) {
                    showFallback(activity, "Diese Einstellung gibt es auf der Uhr nicht.")
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun showFallback(activity: Activity, reason: String?) {
        val name = Prefs(activity).availableVersionName
        Ui.dialog(activity)
            .setTitle("Update nicht automatisch möglich")
            .setMessage(
                (reason?.let { "$it\n\n" } ?: "") +
                    "Version $name liegt auf GitHub bereit (${BuildConfig.UPDATE_REPO}). " +
                    "Installiere sie per ADB über WLAN – siehe Anleitung im README."
            )
            .setPositiveButton("OK", null)
            .show()
    }

    /** Seitenzustand sichern, bevor das Update die App beendet. */
    private fun saveBrowserState() {
        val latch = CountDownLatch(1)
        main.post {
            try {
                MainTab.persistState()
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        Thread.sleep(300) // Schreiben läuft auf eigenem Thread, ist aber winzig
    }

    // ---------------- Netzwerk ----------------

    /**
     * HTTPS-Verbindung mit manuell verfolgten Weiterleitungen – nur zu GitHub-Hosts.
     * [network]: vom Job bereitgestelltes (WLAN-)Netz; [rangeFrom] > 0 setzt einen Download fort.
     */
    private fun open(start: String, network: Network?, rangeFrom: Long = 0): HttpsURLConnection {
        var current = URL(start)
        repeat(6) {
            check(current.protocol == "https" && current.host in ALLOWED_HOSTS) { "Unerwartete Adresse: ${current.host}" }
            val c = (network?.openConnection(current) ?: current.openConnection()) as HttpsURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "WearInternet/" + BuildConfig.VERSION_NAME)
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
            val code = c.responseCode
            if (code in 300..399) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                checkNotNull(location) { "Weiterleitung ohne Ziel" }
                current = URL(current, location)
                return@repeat
            }
            if (code != 200 && !(code == 206 && rangeFrom > 0) && !(code == 416 && rangeFrom > 0)) {
                c.disconnect()
                error("Server antwortet mit HTTP $code")
            }
            return c
        }
        error("Zu viele Weiterleitungen")
    }

    private fun readLimited(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            check(out.size() <= limit) { "Antwort zu groß" }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun fetchInfo(network: Network?): Info? {
        val conn = open("https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest/download/update.json", network)
        val text = try {
            conn.inputStream.use { readLimited(it, MAX_JSON_BYTES) }
        } finally {
            conn.disconnect()
        }
        val json = JSONObject(text)
        val tag = json.getString("tag")
        check(SAFE_NAME.matches(tag)) { "Ungültiger Release-Name" }
        val apks = json.getJSONObject("apks")
        val abi = Build.SUPPORTED_ABIS.firstOrNull { apks.has(it) } ?: return null
        val apk = apks.getJSONObject(abi)
        val file = apk.getString("file")
        check(SAFE_NAME.matches(file) && file.endsWith(".apk")) { "Ungültiger Dateiname" }
        val sha = apk.getString("sha256").lowercase()
        check(Regex("^[0-9a-f]{64}$").matches(sha)) { "Ungültige Prüfsumme" }
        return Info(
            versionCode = json.getInt("versionCode"),
            versionName = json.optString("versionName").take(40),
            tag = tag,
            apkName = file,
            sha256 = sha,
            size = apk.optLong("size", -1L),
        )
    }

    // ---------------- Laden & Prüfen ----------------

    private fun updateDir(context: Context) = File(context.cacheDir, "update").apply { mkdirs() }

    /** Fertig geladene und geprüfte APK (optional passend zu [info]) oder null. */
    private fun readyFile(context: Context, info: Info? = null): File? {
        val prefs = Prefs(context)
        val code = prefs.readyUpdateCode
        if (code <= BuildConfig.VERSION_CODE) return null
        if (info != null && info.versionCode != code) return null
        val name = prefs.readyUpdateFile
        if (!SAFE_NAME.matches(name)) return null
        return File(updateDir(context), name).takeIf { it.isFile }
    }

    /** Lädt (bzw. setzt fort), prüft und merkt sich die APK als installationsbereit. */
    private fun prepare(context: Context, info: Info, network: Network?, stopped: () -> Boolean, onProgress: ((Int) -> Unit)?): File {
        val file = download(context, info, network, stopped, onProgress)
        verifyApk(context, file)
        val prefs = Prefs(context)
        prefs.readyUpdateFile = file.name
        prefs.readyUpdateCode = info.versionCode
        return file
    }

    private fun download(context: Context, info: Info, network: Network?, stopped: () -> Boolean, onProgress: ((Int) -> Unit)?): File {
        val dir = updateDir(context)
        val done = File(dir, "${info.versionCode}-${info.sha256.take(16)}.apk")
        val part = File(dir, done.name + ".part")
        dir.listFiles()?.forEach { if (it != part) it.delete() } // ältere Versionen weg

        var offset = if (part.isFile) part.length() else 0L
        if (info.size > 0 && offset == info.size) {
            // Schon vollständig geladen (z. B. vor dem Prüfen unterbrochen).
            if (sha256(part) == info.sha256 && part.renameTo(done)) return done
            part.delete()
            offset = 0
        } else if (info.size in 1 until offset) {
            part.delete() // größer als erwartet → neu
            offset = 0
        }
        val url = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/${info.tag}/${info.apkName}"
        var conn = open(url, network, offset)
        if (offset > 0) {
            val range = conn.getHeaderField("Content-Range").orEmpty()
            if (conn.responseCode != 206 || !range.startsWith("bytes $offset-")) {
                // Server setzt nicht fort → von vorn
                conn.disconnect()
                part.delete()
                offset = 0
                conn = open(url, network, 0)
            }
        }
        val total = if (info.size > 0) info.size else offset + conn.contentLengthLong
        var read = offset
        var lastPct = -1
        try {
            conn.inputStream.use { input ->
                FileOutputStream(part, offset > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (stopped()) throw Stopped()
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        check(read <= MAX_APK_BYTES) { "Datei zu groß" }
                        out.write(buf, 0, n)
                        if (onProgress != null && total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != lastPct && pct % 5 == 0) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if ((info.size > 0 && part.length() != info.size) || sha256(part) != info.sha256) {
            part.delete()
            error("Prüfsumme stimmt nicht – Download verworfen")
        }
        check(part.renameTo(done)) { "Datei konnte nicht gespeichert werden" }
        return done
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun signers(info: PackageInfo?): Set<String> =
        info?.signingInfo?.apkContentsSigners?.map { sha256(it.toByteArray()) }?.toSet() ?: emptySet()

    @Suppress("DEPRECATION")
    private fun verifyApk(context: Context, file: File) {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Keine gültige APK")
        check(archive.packageName == context.packageName) { "APK gehört zu einer anderen App" }
        check(archive.longVersionCode > BuildConfig.VERSION_CODE) { "APK ist nicht neuer" }
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val newSigners = signers(archive)
        check(newSigners.isNotEmpty() && newSigners == signers(installed)) {
            "Signatur passt nicht zur installierten App"
        }
    }

    // ---------------- Installieren ----------------

    private fun commit(context: Context, file: File, versionCode: Int, auto: Boolean) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) {
                // Ohne Nachfrage, weil sich die App selbst aktualisiert und
                // UPDATE_PACKAGES_WITHOUT_USER_ACTION deklariert (GitHub-Variante).
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 256 * 1024) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallResultReceiver::class.java)
                    .setPackage(context.packageName)
                    .putExtra(InstallResultReceiver.EXTRA_AUTO, auto)
                    .putExtra(InstallResultReceiver.EXTRA_VERSION_CODE, versionCode)
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            try {
                installer.abandonSession(sessionId)
            } catch (_: Exception) {
            }
            throw e
        }
    }
}
