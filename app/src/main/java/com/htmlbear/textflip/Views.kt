package com.htmlbear.textflip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.PersistableBundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.math.roundToInt

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
val Context.night get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
fun Context.ink(light: String, dark: String) = Color.parseColor(if (night) dark else light)
val Context.paper get() = ink("#FFFFFF", "#1C2629")
val Context.fg get() = ink("#17292F", "#EEF5F5")
val Context.muted get() = ink("#526570", "#B6C5CB")
val Context.accent get() = ink("#006D60", "#82E7C8")
val Context.tint get() = ink("#D9F4EB", "#16453F")
val Context.danger get() = ink("#B03535", "#FF9D9D")
val Context.line get() = ink("#DDE6E9", "#334246")
fun View.pad(x: Int, y: Int = x) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
fun Context.round(fill: Int, radius: Int = 16) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(fill)
}
fun View.action(fill: Int = Color.TRANSPARENT, radius: Int = 12, press: () -> Unit) {
    background = RippleDrawable(ColorStateList.valueOf(0x2600A388), context.round(fill, radius), null)
    setOnClickListener { press() }
    isFocusable = true
}
fun Context.label(value: String, sp: Int = 15, color: Int = fg, bold: Boolean = false) =
    TextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
fun Context.box(horizontal: Boolean = false) = LinearLayout(this).apply {
    orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    if (horizontal) gravity = Gravity.CENTER_VERTICAL
}
fun LinearLayout.add(v: View, weight: Float = 0f, top: Int = 0, width: Int = if (orientation == LinearLayout.VERTICAL) MATCH else WRAP, height: Int = WRAP) {
    addView(v, LinearLayout.LayoutParams(width, height, weight).apply { topMargin = context.dp(top) })
}
fun LinearLayout.flex(v: View) = if (orientation == LinearLayout.VERTICAL) add(v, 1f, height = 0) else add(v, 1f, width = 0)
fun Context.button(title: String, primary: Boolean = false, click: () -> Unit): TextView =
    label(title, 15, if (primary) ink("#FFFFFF", "#082D27") else accent, true).apply {
        action(if (primary) accent else tint, press = click)
        minHeight = dp(48)
        pad(12, 8)
        gravity = Gravity.CENTER
    }
fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
fun Context.copyPhrase(value: String) {
    try {
        val clip = ClipData.newPlainText("TextFlip", value)
        clip.description.extras = PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        if (android.os.Build.VERSION.SDK_INT < 33) toast("Скопировано")
    } catch (_: RuntimeException) { toast("Буфер обмена недоступен") }
}
