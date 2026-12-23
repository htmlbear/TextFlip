package com.htmlbear.textflip

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.text.TextUtils
import android.view.*
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.roundToInt

/** One non-focusable accessibility window. Its lifetime never outlasts the current editor. */
class Popup(private val service: FlipService, private val close: () -> Unit) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var expanded: Choice? = null
    private var last: List<Choice> = emptyList()
    private var callback: ((Choice) -> Unit)? = null

    fun hide() {
        val old = root
        root = null
        windowParams = null
        last = emptyList()
        expanded = null
        callback = null
        if (old != null) runCatching { wm.removeViewImmediate(old) }
    }

    private fun screen(): Rect {
        if (Build.VERSION.SDK_INT >= 30) return wm.currentWindowMetrics.bounds
        val metrics = service.resources.displayMetrics
        return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
    }

    private fun keyboardTop(bounds: Rect): Int {
        val frame = Rect()
        return try {
            val windows = service.windows
            try {
                for (window in windows) {
                    if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        window.getBoundsInScreen(frame)
                        if (frame.top in bounds.height() / 4 until bounds.height()) return frame.top
                    }
                }
                (bounds.height() * 0.57f).roundToInt()
            } finally {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < 33) windows.forEach { it.recycle() }
            }
        } catch (_: RuntimeException) { (bounds.height() * 0.57f).roundToInt() }
    }

    fun show(items: List<Choice>, selected: (Choice) -> Unit) {
        callback = selected
        if (items == last && root?.isAttachedToWindow == true) return
        expanded = null
        last = items
        render()
    }

    private fun render(): Unit = with(service) {
        try {
            val bounds = screen()
            val top = dp(34)
            val bottom = keyboardTop(bounds) - dp(8)
            val room = (bottom - top).coerceAtLeast(dp(96)).coerceAtMost(bounds.height())
            val width = (bounds.width() * prefs.getInt("width", 82) / 100).coerceAtMost(dp(430))
            val barHeight = dp(40)
            val scale = prefs.getInt("font", 16)
            val list = box()
            val visible = expanded?.let { listOf(it) } ?: last
            visible.forEachIndexed { index, item ->
                if (index > 0) list.add(View(service).apply { setBackgroundColor(line) }, height = 1)
                val row = box(true)
                val text = box().apply {
                    pad(14, 8)
                    add(label(item.title, scale + 1, accent, true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    add(label(item.hint, scale).apply {
                        if (expanded == null) {
                            maxLines = 2
                            ellipsize = TextUtils.TruncateAt.END
                        }
                    })
                }
                text.action { callback?.invoke(item) }
                text.setOnLongClickListener {
                    expanded = if (expanded == null) item else null
                    render()
                    true
                }
                row.flex(text)
                row.add(android.widget.ImageView(service).apply {
                    setImageResource(R.drawable.ic_copy)
                    setColorFilter(accent)
                    pad(12)
                    contentDescription = "Копировать"
                    action { copyPhrase(item.value); close() }
                }, width = dp(48), height = dp(52))
                list.add(row)
            }
            val scroll = ScrollView(service).apply { addView(list) }
            val bar = box(true)
            bar.add(label(if (expanded == null) last.size.toString() else "‹", 16, muted).apply {
                gravity = Gravity.CENTER
                if (expanded != null) action { expanded = null; render() }
            }, width = dp(48), height = barHeight)
            val grip = box().apply {
                gravity = Gravity.CENTER
                minimumHeight = barHeight
                add(View(service).apply { background = round(muted, 4) }, width = dp(44), height = dp(4))
                contentDescription = "Перетащите для перемещения. Нажмите для сброса."
            }
            bar.flex(grip)
            bar.add(label("⌄", 23, accent).apply {
                gravity = Gravity.CENTER
                contentDescription = "Скрыть"
                action { close() }
            }, width = dp(48), height = barHeight)
            val container = root ?: box().apply {
                background = round(paper, 15).also { it.setStroke(dp(1), line) }
                clipToOutline = true
                elevation = dp(6).toFloat()
                pad(1)
            }
            container.removeAllViews()
            val maxHeight = minOf(room - barHeight - dp(2), dp(prefs.getInt("lines", 3) * 86))
            list.measure(View.MeasureSpec.makeMeasureSpec(width - dp(2), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            container.add(scroll, height = minOf(list.measuredHeight, maxHeight.coerceAtLeast(dp(40))))
            container.add(bar, height = barHeight)
            val height = scroll.layoutParams.height + barHeight + dp(2)
            val xLimit = (bounds.width() - width).coerceAtLeast(0)
            val yLimit = (bottom - height).coerceAtLeast(top)
            val p = windowParams ?: WindowManager.LayoutParams(
                width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            }
            p.width = width
            p.height = height
            p.alpha = prefs.getInt("opacity", 100) / 100f
            p.x = (xLimit * prefs.getFloat("left", 0.06f)).roundToInt().coerceIn(0, xLimit)
            p.y = (yLimit - prefs.getInt("lift", 0)).coerceIn(top, yLimit)
            enableDrag(grip, p, xLimit, top, yLimit)
            if (root == null) {
                wm.addView(container, p)
                root = container
                windowParams = p
            } else wm.updateViewLayout(container, p)
        } catch (_: RuntimeException) {
            hide()
            service.problem("Не удалось показать окно. Проверьте разрешения HyperOS.")
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun enableDrag(v: View, p: WindowManager.LayoutParams, maxX: Int, top: Int, maxY: Int) {
        var dx = 0f
        var dy = 0f
        var moved = false
        v.setOnClickListener {
            service.prefs.edit().remove("left").remove("lift").apply()
            render()
        }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX - p.x; dy = e.rawY - p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val x = (e.rawX - dx).roundToInt().coerceIn(0, maxX)
                    val y = (e.rawY - dy).roundToInt().coerceIn(top, maxY)
                    if (moved || kotlin.math.abs(x - p.x) + kotlin.math.abs(y - p.y) > service.dp(5)) {
                        moved = true
                        p.x = x
                        p.y = y
                        runCatching { wm.updateViewLayout(root ?: return@setOnTouchListener false, p) }
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick() else {
                    service.prefs.edit().putFloat("left", p.x.toFloat() / maxX.coerceAtLeast(1))
                        .putInt("lift", maxY - p.y).apply()
                }
            }
            true
        }
    }
}
