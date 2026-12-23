package com.htmlbear.textflip

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.view.View
import android.widget.LinearLayout
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun stamp(time: Long): String = if (time == 0L) "пока нет" else
    SimpleDateFormat("dd.MM, HH:mm:ss", Locale.getDefault()).format(Date(time))

private fun Context.switchEnabled(): Boolean {
    val name = ComponentName(this, FlipService::class.java)
    return try {
        Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == name }
    } catch (_: RuntimeException) { false }
}

private fun MainActivity.launch(vararg choices: Intent) {
    for (intent in choices) {
        try {
            startActivity(intent)
            return
        } catch (_: RuntimeException) { /* Another vendor or Android version. */ }
    }
    toast("Откройте настройки телефона вручную")
}

fun MainActivity.servicePage(root: LinearLayout): () -> Unit {
    root.add(label("Служба ввода", 24, fg, true))
    val card = panel(root, "Состояние")
    val current = label("", 16, accent, true)
    val details = label("", 14, muted)
    card.add(current, top = 8)
    card.add(details, top = 8)
    val test = panel(root, "Проверка ввода", "Напишите 1+1== или начало своего сокращения. Для проверки включите нужную функцию в настройках.")
    val input = field("Проверить здесь", true).apply {
        id = R.id.test_input
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        minLines = 2
        minHeight = dp(84)
        isSaveEnabled = false
    }
    test.add(input, top = 10)
    fun update() {
        status()
        val on = Health.connected
        val switched = switchEnabled()
        val exempt = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        current.text = when {
            !prefs.getBoolean("enabled", true) -> "Пауза в настройках TextFlip"
            on -> "Служба подключена"
            switched -> "Доступ включён, связи со службой нет"
            else -> "Требуется доступ"
        }
        current.setTextColor(if (on) accent else danger)
        details.text = buildString {
            append("Подключение • " + stamp(Health.connectedAt))
            append("\nПроверка службы • " + stamp(Health.lastCheck))
            append("\nСобытие ввода • " + stamp(Health.lastInput))
            append("\nВставка • " + stamp(Health.lastWrite))
            append("\nИсключение из Doze • " + if (exempt) "есть" else "нет")
            if (prefs.getBoolean("allowOnly", false)) append("\nВключён список разрешённых приложений")
            Health.lastIssue?.let { append("\nПоследнее замечание • $it") }
        }
    }
    card.add(button("Обновить состояние") { update() }, top = 12)
    card.add(button("Восстановить подсказки") {
        val ok = Health.service?.restore() == true
        toast(if (ok) "Настройки службы применены" else "Нет подключения. Проверьте специальные возможности.")
        update()
    }, top = 8)
    val service = panel(root, "Доступ к вводу",
        "Служба специальных возможностей получает доступ к содержимому экрана, читает активное поле и меняет текст при вводе команды или выборе подсказки. История ввода не записывается. Сетевого доступа нет.")
    service.add(button("Специальные возможности", true) {
        launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
    }, top = 12)
    val hyper = panel(root, "Настройка HyperOS",
        "1. Включите фоновый автозапуск для TextFlip.\n\n2. В экономии батареи приложения выберите «Нет ограничений».\n\n3. Если доступ заблокирован для установленного вручную APK, проверьте меню карточки приложения. Разрешайте ограниченные настройки только для своей проверенной сборки.")
    val app = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
    hyper.add(button("Фоновый автозапуск") {
        launch(Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"), app)
    }, top = 12)
    hyper.add(button("Карточка TextFlip") { launch(app) }, top = 8)
    hyper.add(button("Оптимизация батареи Android") {
        launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), app)
    }, top = 8)
    hyper.add(label("Параметры Doze и HyperOS различаются. Названия пунктов зависят от прошивки.", 13, muted), top = 10)
    panel(root, "Плитка TextFlip",
        "Добавьте её через редактирование шторки. Нажатие сбрасывает зависшее окно и заново применяет настройки подключённой службы. При разрыве связи откроется этот экран.")
    return { update() }
}

class RepairTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        paint()
    }

    private fun paint() {
        qsTile?.apply {
            val connected = Health.connected
            val enabled = prefs.getBoolean("enabled", true)
            state = if (connected && enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = when {
                !enabled -> "Пауза"
                connected -> "Обновить службу"
                else -> "Проверить доступ"
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { repair() } else repair()
    }

    // The PendingIntent overload does not exist until API 34.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun launchBeforeAndroid14(intent: Intent) {
        check(Build.VERSION.SDK_INT < 34)
        startActivityAndCollapse(intent)
    }

    private fun repair() {
        if (prefs.getBoolean("enabled", true) && Health.service?.restore() == true) {
            toast("TextFlip • подсказки обновлены")
        } else {
            val intent = Intent(this, MainActivity::class.java).putExtra("tab", 3)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 3, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                launchBeforeAndroid14(intent)
            }
        }
        paint()
    }
}
