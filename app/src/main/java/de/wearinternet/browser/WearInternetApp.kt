package de.wearinternet.browser

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.lang.ref.WeakReference

/**
 * Hinweis: GeckoView startet Inhalte in eigenen Prozessen, in denen diese Klasse ebenfalls erzeugt wird.
 * Darum passiert hier bewusst nichts Teures – die Gecko-Engine wird erst in der Browser-Activity gestartet.
 */
class WearInternetApp : Application() {
    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(ActivityTracker)
    }
}

/** Merkt sich die zuletzt aktive Activity (für Dialoge von Webseiten) und ob die App gerade sichtbar ist. */
object ActivityTracker : Application.ActivityLifecycleCallbacks {
    private var resumed: WeakReference<Activity>? = null
    @Volatile private var started = 0

    /** true, solange eine Activity der App sichtbar ist (z. B. kein Update-Neustart während der Nutzung). */
    val visible: Boolean get() = started > 0

    val current: Activity?
        get() = resumed?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    override fun onActivityResumed(activity: Activity) {
        resumed = WeakReference(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) {
        started++
    }

    override fun onActivityStopped(activity: Activity) {
        if (started > 0) started--
    }

    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
