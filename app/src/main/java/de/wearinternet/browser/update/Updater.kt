package de.wearinternet.browser.update

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import de.wearinternet.browser.BuildConfig
import de.wearinternet.browser.Prefs
import de.wearinternet.browser.Ui
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Eingebauter Updater (nur GitHub-Variante):
 *  1. prüft höchstens 1× täglich beim Start die Datei update.json im neuesten GitHub-Release,
 *  2. lädt die passende APK (Prozessor-Architektur), prüft SHA-256, Paketname, Version und Signatur,
 *  3. übergibt sie an den Android-Installer (Bestätigung durch dich).
 * Klappt das auf der Uhr nicht, zeigt die App nur "Update verfügbar" mit Hinweis auf ADB an.
 */
object Updater {
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_JSON_BYTES = 64 * 1024
    private const val MAX_APK_BYTES = 400L * 1024 * 1024
    private val ALLOWED_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
    )
    private val SAFE_NAME = Regex("^[A-Za-z0-9._-]{1,128}$")

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var checking = false
    @Volatile private var installing = false
    @Volatile private var cached: Info? = null

    private class Info(
        val versionCode: Int,
        val versionName: String,
        val tag: String,
        val apkName: String,
        val sha256: String,
        val size: Long,
    )

    fun isConfigured(): Boolean =
        BuildConfig.UPDATER_ENABLED && !BuildConfig.DEBUG && BuildConfig.UPDATE_REPO.isNotEmpty()

    /** Versionsname eines verfügbaren Updates oder null. */
    fun availableUpdateName(context: Context): String? {
        if (!isConfigured()) return null
        val prefs = Prefs(context)
        if (prefs.availableVersionCode <= BuildConfig.VERSION_CODE) return null
        return prefs.availableVersionName.ifEmpty { prefs.availableVersionCode.toString() }
    }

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
                fetchInfo()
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
                    if (isNew && !force) Ui.toast(app, "Update ${info.versionName} verfügbar (im Menü)")
                    onDone(true)
                } else {
                    if (info != null) prefs.availableVersionCode = 0
                    onDone(false)
                }
            }
        }
    }

    fun install(activity: Activity) {
        if (!isConfigured() || installing) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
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
            return
        }
        installing = true
        val app = activity.applicationContext
        val progress = Ui.dialog(activity)
            .setTitle("Update")
            .setMessage("Wird geladen …")
            .setCancelable(false)
            .show()
        io.execute {
            val result = runCatching {
                val info = cached ?: fetchInfo() ?: error("Kein passendes Update gefunden")
                check(info.versionCode > BuildConfig.VERSION_CODE) { "Die App ist bereits aktuell" }
                val file = download(app, info) { pct -> main.post { progress.setMessage("Wird geladen … $pct %") } }
                main.post { progress.setMessage("Wird geprüft …") }
                verifyApk(app, file)
                commit(app, file)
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

    // ---------------- Netzwerk ----------------

    /** HTTPS-Verbindung mit manuell verfolgten Weiterleitungen – nur zu GitHub-Hosts. */
    private fun open(start: String): HttpsURLConnection {
        var current = URL(start)
        repeat(6) {
            check(current.protocol == "https" && current.host in ALLOWED_HOSTS) { "Unerwartete Adresse: ${current.host}" }
            val c = current.openConnection() as HttpsURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.useCaches = false
            c.setRequestProperty("User-Agent", "WearInternet/" + BuildConfig.VERSION_NAME)
            val code = c.responseCode
            if (code in 300..399) {
                val location = c.getHeaderField("Location")
                c.disconnect()
                checkNotNull(location) { "Weiterleitung ohne Ziel" }
                current = URL(current, location)
                return@repeat
            }
            if (code != 200) {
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

    private fun fetchInfo(): Info? {
        val conn = open("https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest/download/update.json")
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

    private fun download(context: Context, info: Info, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "update.apk")
        val conn = open("https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/${info.tag}/${info.apkName}")
        val total = conn.contentLengthLong
        val digest = MessageDigest.getInstance("SHA-256")
        var read = 0L
        var lastPct = -1
        try {
            conn.inputStream.use { input ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        check(read <= MAX_APK_BYTES) { "Datei zu groß" }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        if (total > 0) {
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
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        if (hex != info.sha256 || (info.size > 0 && read != info.size)) {
            target.delete()
            error("Prüfsumme stimmt nicht – Download verworfen")
        }
        return target
    }

    // ---------------- Prüfen & Installieren ----------------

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

    private fun commit(context: Context, file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
    }
}
