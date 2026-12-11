package de.wearinternet.browser

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.PanZoomController
import kotlin.math.abs
import kotlin.math.sign

/**
 * GeckoView, die beim Aufsetzen des Fingers mitteilt, in welche Richtungen die Seite unter dem
 * Finger noch scrollen kann (Geckos eigene Auswertung, kostet keine zusätzlichen Meldungen).
 */
class PanGeckoView(context: Context) : GeckoView(context) {
    /** Wird mit (Geste, auswertbar, scrollbare Richtungen) aufgerufen. */
    var onDownResult: ((gesture: Int, contentHandles: Boolean, scrollable: Int) -> Unit)? = null
    var gesture = 0

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val callback = onDownResult
        if (callback != null && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val id = ++gesture
            onTouchEventForDetailResult(event).accept({ detail ->
                if (detail != null) {
                    callback(
                        id,
                        detail.handledResult() == PanZoomController.INPUT_RESULT_HANDLED_CONTENT,
                        detail.scrollableDirections(),
                    )
                }
            }, { _ -> })
            return true
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Hält die Webseite und erlaubt, sie über ihren Rand hinaus zu schieben: Ist die Seite in einer
 * Richtung am Ende, wandert beim Weiterwischen die ganze Ansicht mit (dahinter schwarz). So lassen
 * sich die Ecken, die das runde Display abschneidet, in die Mitte holen.
 *
 * Funktionsweise: Die Ansicht wird um genau die Fingerbewegung verschoben, die Gecko nicht mehr
 * umsetzen kann. Weil Android Touch-Koordinaten in die verschobene Ansicht umrechnet, sieht Gecko
 * für diesen Anteil einen stillstehenden Finger – Tippen, Zoomen und normales Scrollen bleiben
 * unverändert. Wischt man zurück, wird zuerst die Verschiebung abgebaut, dann scrollt die Seite.
 */
class EdgePanLayout(context: Context) : FrameLayout(context) {
    private var view: PanGeckoView? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    var panEnabled = false
        set(value) {
            if (field == value) return
            field = value
            // Aus → Gecko gar nicht erst nach Scroll-Richtungen fragen (keine zusätzliche Arbeit pro Tipp).
            view?.onDownResult = if (value) downCallback else null
            if (!value) reset(animate = false)
        }

    private var downCallback: ((Int, Boolean, Int) -> Unit)? = null

    /** Wie weit die Seite höchstens über den Rand geschoben werden kann (Anteil der Breite/Höhe). */
    var maxFraction = 0.2f

    // Zustand der aktuellen Geste
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var multiTouch = false
    private var lockX = false // nur waagerecht
    private var lockY = false // nur senkrecht
    private var resultKnown = false
    private var contentHandles = false
    private var scrollable = 0

    fun attach(gecko: PanGeckoView) {
        view = gecko
        if (gecko.parent == null) addView(gecko, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        downCallback = { gesture, handles, directions ->
            if (gesture == gecko.gesture) {
                contentHandles = handles
                scrollable = directions
                resultKnown = true
            }
        }
        gecko.onDownResult = if (panEnabled) downCallback else null
    }

    /** Verschiebung zurücknehmen (z. B. bei einer neuen Seite). */
    fun reset(animate: Boolean = true) {
        val v = view ?: return
        if (v.translationX == 0f && v.translationY == 0f) return
        if (animate) {
            v.animate().translationX(0f).translationY(0f).setDuration(180).start()
        } else {
            v.animate().cancel()
            v.translationX = 0f
            v.translationY = 0f
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val v = view
        if (panEnabled && v != null) track(ev, v)
        return super.dispatchTouchEvent(ev)
    }

    private fun track(ev: MotionEvent, v: PanGeckoView) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().cancel()
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                lastY = ev.y
                dragging = false
                multiTouch = false
                lockX = false
                lockY = false
                resultKnown = false
                contentHandles = false
                scrollable = 0
            }
            MotionEvent.ACTION_POINTER_DOWN -> multiTouch = true // Zwei-Finger-Zoom: nichts verschieben
            MotionEvent.ACTION_MOVE -> {
                if (multiTouch || ev.pointerCount > 1) return
                val x = ev.x
                val y = ev.y
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                if (!dragging) {
                    val tx = abs(x - downX)
                    val ty = abs(y - downY)
                    if (tx < slop && ty < slop) return
                    dragging = true
                    // Klar waagerecht oder senkrecht → nur diese Achse (wie Geckos Achsensperre),
                    // damit die Seite beim normalen Scrollen nicht seitlich wackelt.
                    lockY = ty > tx * 2f
                    lockX = tx > ty * 2f
                    return
                }
                // Erst entscheiden, wenn Gecko gemeldet hat, wohin die Seite scrollen kann.
                if (!resultKnown || contentHandles) return
                val maxX = width * maxFraction
                val maxY = height * maxFraction
                if (!lockY && dx != 0f) {
                    val flag = if (dx > 0) PanZoomController.SCROLLABLE_FLAG_LEFT else PanZoomController.SCROLLABLE_FLAG_RIGHT
                    val canFollow = (scrollable and flag) != 0
                    val t = shift(v.translationX, dx, canFollow, maxX)
                    if (t != v.translationX) v.translationX = t
                }
                if (!lockX && dy != 0f) {
                    val flag = if (dy > 0) PanZoomController.SCROLLABLE_FLAG_TOP else PanZoomController.SCROLLABLE_FLAG_BOTTOM
                    val canFollow = (scrollable and flag) != 0
                    val t = shift(v.translationY, dy, canFollow, maxY)
                    if (t != v.translationY) v.translationY = t
                }
            }
        }
    }

    /**
     * Teilt die Fingerbewegung [d] auf: Zuerst wird eine bestehende Verschiebung in Gegenrichtung
     * abgebaut; kann die Seite in Bewegungsrichtung nicht weiter scrollen, wandert die Ansicht mit.
     */
    private fun shift(current: Float, d: Float, pageCanFollow: Boolean, max: Float): Float {
        var offset = current
        var rest = d
        if (offset != 0f && sign(rest) != sign(offset)) {
            val back = if (abs(rest) >= abs(offset)) -offset else rest
            offset += back
            rest -= back
        }
        if (rest != 0f && !pageCanFollow) offset = (offset + rest).coerceIn(-max, max)
        return offset
    }
}
