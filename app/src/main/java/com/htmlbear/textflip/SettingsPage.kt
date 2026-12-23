package com.htmlbear.textflip

import android.app.AlertDialog
import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Switch

fun MainActivity.panel(parent: LinearLayout, heading: String, description: String = ""): LinearLayout {
    val card = box().apply {
        background = round(paper)
        pad(16)
    }
    card.add(label(heading, 18, fg, true))
    if (description.isNotEmpty()) card.add(label(description, 14, muted), top = 6)
    parent.add(card, top = 14)
    return card
}

private fun MainActivity.toggle(parent: LinearLayout, key: String, title: String, default: Boolean = true) {
    val v = Switch(this).apply {
        text = title
        textSize = 15f
        setTextColor(fg)
        minHeight = dp(50)
        switchPadding = dp(12)
        isChecked = prefs.getBoolean(key, default)
        setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(key, checked).apply()
            Health.service?.configure()
            status()
        }
    }
    parent.add(v, top = 3)
}

private fun MainActivity.picker(parent: LinearLayout, key: String, title: String, default: Int, values: List<Int>, unit: String = "") {
    val row = box(true)
    row.minimumHeight = dp(48)
    row.flex(label(title))
    val amount = label(prefs.getInt(key, default).toString() + unit, 16, accent, true)
    row.add(amount)
    row.action {
        val labels = values.map { it.toString() + unit }.toTypedArray()
        AlertDialog.Builder(this).setTitle(title).setSingleChoiceItems(labels,
            values.indexOf(prefs.getInt(key, default))) { dialog, index ->
            prefs.edit().putInt(key, values[index]).apply()
            amount.text = labels[index]
            Health.service?.configure()
            dialog.dismiss()
        }.show()
    }
    parent.add(row)
}

fun MainActivity.settingsPage(root: LinearLayout) {
    root.add(label("Настройки", 24, fg, true))
    val suggest = panel(root, "Подстановка", "Введите .. для избранного или ..слово для поиска по тексту. У каждой фразы есть свой режим вставки.")
    toggle(suggest, "enabled", "Подсказки и вычисления")
    toggle(suggest, "space", "Замена по пробелу")
    picker(suggest, "min", "Символов до подсказки", 2, listOf(1, 2, 3, 4))
    val calc = panel(root, "Калькулятор", "Введите 1+1== для 1+1=2 или быстро наберите 1+1=== для 2. Нажатие на результат оставляет только число.")
    toggle(calc, "calc", "Считать примеры")
    toggle(calc, "preview", "Показывать результат при вводе")
    toggle(calc, "grouping", "Разделять тысячи", false)
    picker(calc, "decimals", "Знаков после запятой", 6, listOf(0, 1, 2, 3, 4, 6, 8, 10))
    val window = panel(root, "Окно подсказок", "Перетащите за полоску или нажмите на неё, чтобы вернуть окно на место. Удерживайте фразу для просмотра.")
    picker(window, "width", "Ширина", 82, listOf(60, 70, 75, 82, 90, 96), "%")
    picker(window, "opacity", "Непрозрачность", 100, listOf(65, 75, 85, 95, 100), "%")
    picker(window, "font", "Размер текста", 16, listOf(13, 14, 15, 16, 17, 18, 20, 22))
    picker(window, "lines", "Высота в строках списка", 3, listOf(1, 2, 3, 4, 5))
    val apps = panel(root, "Приложения", "По умолчанию обрабатываются доступные текстовые поля, кроме распознанных паролей. Для максимальной приватности ограничьте список нужными мессенджерами.")
    toggle(apps, "allowOnly", "Только разрешённые приложения", false)
    apps.add(button("Выбрать разрешённые") { chooseApps(true) }, top = 8)
    apps.add(button("Выбрать исключения") { chooseApps(false) }, top = 8)
    apps.add(label("Исключения действуют в обычном режиме. В режиме «Только разрешённые» используется только первый список.", 13, muted), top = 10)
    root.add(label("TextFlip  0.1.0", 13, muted).apply { gravity = Gravity.CENTER; pad(12) })
}

@Suppress("DEPRECATION")
private fun MainActivity.chooseApps(allow: Boolean) {
    val key = if (allow) "allow" else "deny"
    val chosen = prefs.getStringSet(key, emptySet()).orEmpty().toMutableSet()
    val pm = packageManager
    library.io({
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0).filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .sortedBy { it.second.lowercase() }
    }) { result ->
        if (!alive) return@io
        val apps = result.getOrElse { report(it); return@io }
        val checked = BooleanArray(apps.size) { apps[it].first in chosen }
        val names = apps.map { it.second + "\n" + it.first }.toTypedArray()
        AlertDialog.Builder(this).setTitle(if (allow) "Разрешённые" else "Исключения")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                if (on) chosen.add(apps[i].first) else chosen.remove(apps[i].first)
            }.setNegativeButton("Отмена", null).setPositiveButton("Сохранить") { _, _ ->
                prefs.edit().putStringSet(key, chosen).apply()
                Health.service?.configure()
            }.show()
    }
}
