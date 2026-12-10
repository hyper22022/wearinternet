package de.wearinternet.browser.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import de.wearinternet.browser.Prefs
import de.wearinternet.browser.Ui
import java.io.File

/**
 * Ergebnis der Update-Installation. Nicht exportiert: nur der System-Installer (über unseren
 * PendingIntent) kann diesen Empfänger erreichen.
 */
class InstallResultReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_AUTO = "de.wearinternet.browser.update.AUTO"
        const val EXTRA_VERSION_CODE = "de.wearinternet.browser.update.VERSION_CODE"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val auto = intent.getBooleanExtra(EXTRA_AUTO, false)
        val code = intent.getIntExtra(EXTRA_VERSION_CODE, 0)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (auto) {
                    // Android erlaubt das stille Update hier nicht. Nicht im Hintergrund nachfragen:
                    // Sitzung verwerfen, die geprüfte APK bleibt liegen, das Menü bietet das Update an.
                    Prefs(context).autoInstallFailedCode = code
                    abandon(context, intent)
                    return
                }
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) {
                    Ui.toast(context, "Installationsdialog nicht verfügbar – bitte per ADB aktualisieren", long = true)
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(confirm)
                } catch (_: Exception) {
                    Ui.toast(context, "Installationsdialog nicht verfügbar – bitte per ADB aktualisieren", long = true)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                // Läuft bereits in der neuen Version.
                val prefs = Prefs(context)
                prefs.readyUpdateCode = 0
                prefs.readyUpdateFile = ""
                File(context.cacheDir, "update").deleteRecursively()
            }
            else -> {
                if (auto) {
                    // Nicht erneut automatisch versuchen; per Menü bleibt es möglich.
                    Prefs(context).autoInstallFailedCode = code
                    return
                }
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Ui.toast(context, "Update nicht installiert" + (message?.let { ": $it" } ?: ""), long = true)
                val prefs = Prefs(context)
                prefs.readyUpdateCode = 0
                prefs.readyUpdateFile = ""
                File(context.cacheDir, "update").deleteRecursively()
            }
        }
    }

    private fun abandon(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sessionId < 0) return
        try {
            context.packageManager.packageInstaller.abandonSession(sessionId)
        } catch (_: Exception) {
        }
    }
}
