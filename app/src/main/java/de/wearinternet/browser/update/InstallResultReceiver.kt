package de.wearinternet.browser.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import de.wearinternet.browser.Ui
import java.io.File

/**
 * Ergebnis der Update-Installation. Nicht exportiert: nur der System-Installer (über unseren
 * PendingIntent) kann diesen Empfänger erreichen.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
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
                File(context.cacheDir, "update").deleteRecursively()
            }
            else -> {
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                Ui.toast(context, "Update nicht installiert" + (message?.let { ": $it" } ?: ""), long = true)
                File(context.cacheDir, "update").deleteRecursively()
            }
        }
    }
}
