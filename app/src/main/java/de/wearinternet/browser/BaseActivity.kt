package de.wearinternet.browser

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import org.mozilla.geckoview.ScreenLength
import kotlin.math.roundToInt

/** Gemeinsame Basis: Lünette / Drehkrone scrollt die jeweils sichtbare Liste oder Webseite. */
abstract class BaseActivity : ComponentActivity() {

    /** Liste, die mit der Lünette gescrollt werden soll. */
    protected open fun rotaryTarget(): View? = null

    // Wiederverwendete Objekte für synthetische Mausrad-Ereignisse (keine Allokation pro Raste).
    private val wheelProps = arrayOf(MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_MOUSE
    })
    private val wheelCoords = arrayOf(MotionEvent.PointerCoords())

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_SCROLL && ev.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            // Im Uhrzeigersinn liefert die Lünette negative Werte → nach unten scrollen.
            val delta = -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
            if (delta != 0f && onRotary(delta)) return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    protected open fun onRotary(delta: Float): Boolean {
        val target = rotaryTarget() ?: return false
        val px = (delta * ViewConfiguration.get(this).scaledVerticalScrollFactor).roundToInt()
        when (target) {
            is RecyclerView -> target.smoothScrollBy(0, px)
            is ScrollView -> target.smoothScrollBy(0, px)
            else -> target.scrollBy(0, px)
        }
        return true
    }

    /**
     * Scrollt eine Webseite mit der Lünette.
     *
     * Standard: Die Drehung wird als Mausrad-Ereignis an Geckos asynchrones Scrollen (APZ) gegeben.
     * Das läuft auf dem Compositor-Thread – flüssig und unabhängig davon, ob das JavaScript der Seite
     * gerade beschäftigt ist. Mehrere Rasten hintereinander werden zu einer Bewegung zusammengefasst.
     *
     * Kompatibilitätsmodus: scrollBy() über die Seite selbst (alte Methode, falls die neue auf einem Gerät
     * nicht greift).
     */
    protected fun scrollWebPage(view: GeckoView, session: GeckoSession, delta: Float, horizontal: Boolean) {
        val prefs = Prefs(this)
        val fraction = prefs.rotaryFraction()
        if (prefs.rotaryCompat || view.width == 0 || view.height == 0) {
            val f = (delta * fraction).coerceIn(-0.9, 0.9)
            val pzc = session.panZoomController
            if (horizontal) {
                pzc.scrollBy(ScreenLength.fromVisualViewportWidth(f), ScreenLength.zero(), PanZoomController.SCROLL_BEHAVIOR_SMOOTH)
            } else {
                pzc.scrollBy(ScreenLength.zero(), ScreenLength.fromVisualViewportHeight(f), PanZoomController.SCROLL_BEHAVIOR_SMOOTH)
            }
            return
        }
        val vc = ViewConfiguration.get(this)
        val c = wheelCoords[0]
        c.clear()
        c.x = view.width / 2f
        c.y = view.height / 2f
        if (horizontal) {
            // Mausrad-Konvention: positiv = nach rechts.
            val px = delta * fraction * view.width
            c.setAxisValue(MotionEvent.AXIS_HSCROLL, (px / vc.scaledHorizontalScrollFactor).toFloat())
        } else {
            // Mausrad-Konvention: negativ = nach unten.
            val px = delta * fraction * view.height
            c.setAxisValue(MotionEvent.AXIS_VSCROLL, (-px / vc.scaledVerticalScrollFactor).toFloat())
        }
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, wheelProps, wheelCoords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        // Nicht recyceln: GeckoView puffert das Ereignis evtl., bis die Ansicht bereit ist.
        session.panZoomController.onMotionEvent(event)
    }
}
