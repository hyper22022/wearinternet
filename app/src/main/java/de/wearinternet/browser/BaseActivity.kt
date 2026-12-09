package de.wearinternet.browser

import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.ScrollView
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt

/** Gemeinsame Basis: Lünette / Drehkrone scrollt die jeweils sichtbare Liste. */
abstract class BaseActivity : ComponentActivity() {

    /** Liste, die mit der Lünette gescrollt werden soll. */
    protected open fun rotaryTarget(): View? = null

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
}
