package de.wearinternet.browser

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

/** Schlanke, programmatisch gebaute Wear-Oberfläche (keine Compose-/AppCompat-Last). */
object Ui {
    const val TEXT = Color.WHITE
    const val TEXT_DIM = 0xFFB4BCC4.toInt()
    const val SURFACE = 0xFF24282C.toInt()
    const val SURFACE_ACCENT = 0xFF5A2E10.toInt()
    const val ACCENT = 0xFFFF8A3D.toInt()

    fun dp(context: Context, value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.resources.displayMetrics).roundToInt()

    fun isRound(context: Context): Boolean = context.resources.configuration.isScreenRound

    /** Innenabstand, damit auf runden Displays nichts am Rand abgeschnitten wird. */
    fun applyListPadding(view: View) {
        val ctx = view.context
        val dm = ctx.resources.displayMetrics
        val h: Int
        val v: Int
        if (isRound(ctx)) {
            h = (dm.widthPixels * 0.09f).roundToInt()
            v = (dm.heightPixels * 0.16f).roundToInt()
        } else {
            h = dp(ctx, 8f)
            v = dp(ctx, 10f)
        }
        view.setPadding(h, v, h, v)
    }

    const val INSET_FULLY_VISIBLE = 4
    val INSET_LABELS = listOf("Vollbild (Ecken abgeschnitten)", "Schmal", "Mittel", "Breit", "Ganz sichtbar")

    /**
     * Abstand der Webseite zum Displayrand als Anteil (seitlich, oben/unten).
     * Ein Rechteck passt nie ganz in einen Kreis: Die Stufen 1–3 lassen die Ecken noch etwas abschneiden,
     * "Ganz sichtbar" legt ein 4:3-Rechteck vollständig in den Kreis (mit kleinem Sicherheitsabstand) –
     * oben und unten bleibt dann Platz für Adresse, Ladebalken und Knöpfe.
     */
    fun webInsetFractions(context: Context, level: Int): Pair<Float, Float> {
        if (!isRound(context)) return 0f to 0f
        return when (level) {
            1 -> 0.06f to 0.03f
            2 -> 0.10f to 0.05f
            3 -> 0.13f to 0.065f
            INSET_FULLY_VISIBLE -> 0.108f to 0.206f // Breite 78,4 %, Höhe 58,8 % → Ecken auf 98 % des Radius
            else -> 0f to 0f
        }
    }

    /** Rückt die GeckoView passend ab und liefert die Abstände in Pixeln (seitlich, oben/unten). */
    fun applyWebInsets(view: View, level: Int): Pair<Int, Int> {
        val dm = view.resources.displayMetrics
        val (fh, fv) = webInsetFractions(view.context, level)
        val h = (dm.widthPixels * fh).roundToInt()
        val v = (dm.heightPixels * fv).roundToInt()
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams ?: return h to v
        if (lp.leftMargin != h || lp.rightMargin != h || lp.topMargin != v || lp.bottomMargin != v) {
            lp.setMargins(h, v, h, v)
            view.layoutParams = lp
        }
        return h to v
    }

    fun rounded(color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(color)
    }

    fun pressable(context: Context, color: Int, radiusDp: Float = 26f): Drawable {
        val r = dp(context, radiusDp).toFloat()
        return RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), rounded(color, r), rounded(Color.WHITE, r))
    }

    /** Vertikale, scrollbare Liste (für Menüs und Einstellungen). */
    fun scrollList(context: Context): Pair<ScrollView, LinearLayout> {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            applyListPadding(this)
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            isFocusable = true
            isFocusableInTouchMode = true
            addView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return scroll to container
    }

    fun header(context: Context, text: CharSequence, big: Boolean = false): TextView = TextView(context).apply {
        this.text = text
        setTextColor(if (big) TEXT else ACCENT)
        textSize = if (big) 16f else 13f
        gravity = Gravity.CENTER
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
        val p = dp(context, 4f)
        setPadding(p, dp(context, 8f), p, dp(context, 4f))
    }

    fun note(context: Context, text: CharSequence): TextView = TextView(context).apply {
        this.text = text
        setTextColor(TEXT_DIM)
        textSize = 12f
        gravity = Gravity.CENTER
        val p = dp(context, 6f)
        setPadding(p, p, p, p)
    }

    fun roundButton(context: Context, glyph: String, description: String, enabled: Boolean = true, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = glyph
            textSize = 20f
            gravity = Gravity.CENTER
            contentDescription = description
            setTextColor(if (enabled) TEXT else 0x55FFFFFF)
            background = pressable(context, SURFACE, 26f)
            isEnabled = enabled
            setOnClickListener { onClick() }
            val size = dp(context, 48f)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(context, 4f)
                marginEnd = dp(context, 4f)
            }
        }

    fun row(context: Context, vararg views: View): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        val p = dp(context, 4f)
        setPadding(0, p, 0, p)
        views.forEach { addView(it) }
    }

    fun toast(context: Context, text: CharSequence, long: Boolean = false) {
        Toast.makeText(context.applicationContext, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    fun dialog(activity: Activity): AlertDialog.Builder = AlertDialog.Builder(activity)

    fun confirm(activity: Activity, title: String, message: String?, yes: String = "Ja", onYes: () -> Unit) {
        dialog(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    fun editText(context: Context, initial: String?, hint: String?, inputType: Int = InputType.TYPE_CLASS_TEXT): EditText =
        EditText(context).apply {
            setText(initial ?: "")
            this.hint = hint
            this.inputType = inputType
            setSingleLine((inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }

    /** Kleiner Texteingabe-Dialog; auf der Uhr öffnet ein Tipp aufs Feld die Tastatur bzw. Spracheingabe. */
    fun textInput(
        activity: Activity,
        title: String,
        initial: String?,
        hint: String?,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        onDone: (String) -> Unit,
    ) {
        val field = editText(activity, initial, hint, inputType)
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(activity, 12f)
            setPadding(p, 0, p, 0)
            addView(field)
        }
        dialog(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onDone(field.text.toString()) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }
}

/** Wear-typischer "Chip": abgerundete Fläche mit Titel, optionalem Untertitel und optionalem Schalter. */
class Chip(context: Context) : LinearLayout(context) {
    val titleView: TextView
    val subtitleView: TextView
    private var trailingView: View? = null

    init {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dp(context, 52f)
        setPadding(Ui.dp(context, 16f), Ui.dp(context, 7f), Ui.dp(context, 12f), Ui.dp(context, 7f))
        background = Ui.pressable(context, Ui.SURFACE)
        isClickable = true
        isFocusable = true
        val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleView = TextView(context).apply {
            setTextColor(Ui.TEXT)
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitleView = TextView(context).apply {
            setTextColor(Ui.TEXT_DIM)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        texts.addView(titleView)
        texts.addView(subtitleView)
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(context, 3f)
            bottomMargin = Ui.dp(context, 3f)
        }
    }

    fun bind(title: CharSequence, subtitle: CharSequence? = null): Chip {
        titleView.text = title
        subtitleView.text = subtitle ?: ""
        subtitleView.visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
        return this
    }

    fun accent(on: Boolean): Chip {
        background = Ui.pressable(context, if (on) Ui.SURFACE_ACCENT else Ui.SURFACE)
        return this
    }

    fun trailing(view: View?): Chip {
        trailingView?.let { removeView(it) }
        trailingView = view
        if (view != null) {
            val lp = view.layoutParams as? LinearLayout.LayoutParams
                ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(view, lp)
        }
        return this
    }
}

// ---- Bequeme Bausteine für Listen ----

fun LinearLayout.addHeader(text: CharSequence, big: Boolean = false): TextView =
    Ui.header(context, text, big).also { addView(it) }

fun LinearLayout.addNote(text: CharSequence): TextView =
    Ui.note(context, text).also { addView(it) }

fun LinearLayout.addChip(
    title: CharSequence,
    subtitle: CharSequence? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Chip = Chip(context).bind(title, subtitle).also { chip ->
    chip.setOnClickListener { onClick() }
    if (onLongClick != null) chip.setOnLongClickListener { onLongClick(); true }
    addView(chip)
}

fun LinearLayout.addToggle(
    title: CharSequence,
    subtitle: CharSequence?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
): Chip {
    val switch = Switch(context).apply {
        isChecked = checked
        isClickable = false
        isFocusable = false
    }
    val chip = Chip(context).bind(title, subtitle).trailing(switch)
    chip.setOnClickListener {
        switch.isChecked = !switch.isChecked
        onChange(switch.isChecked)
    }
    addView(chip)
    return chip
}
