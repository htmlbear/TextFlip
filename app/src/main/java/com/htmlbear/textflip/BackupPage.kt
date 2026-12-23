package com.htmlbear.textflip

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.*

private const val OPEN = 71
private const val CSV = 72
private const val JSON = 73

fun MainActivity.backupPage(root: LinearLayout): () -> Unit {
    root.add(label("Резервные копии", 24, fg, true))
    val count = label("", 15, muted)
    root.add(count, top = 6)
    val load = panel(root, "Импорт", "CSV из Texpand или JSON из TextFlip. Перед записью вы увидите число совпадений и сможете выбрать режим.")
    load.add(button("Выбрать файл", true) { pickBackup() }, top = 14)
    val save = panel(root, "Экспорт", "CSV хранит сокращения, фразы и третий столбец Texpand. JSON сохраняет также режимы, избранное и счётчики. Файлы не зашифрованы.")
    save.add(button("Сохранить CSV") { createDocument(CSV) }, top = 14)
    save.add(button("Сохранить JSON") { createDocument(JSON) }, top = 8)
    val undo = panel(root, "До последнего импорта", "При изменении базы через импорт прежний список остаётся на устройстве. После восстановления списки меняются местами.")
    val restore = button("Восстановить") {
        confirm("Восстановить предыдущий список?", "Текущий список станет резервным.", "Восстановить") {
            applyBackup(null, ImportMode.REPLACE)
        }
    }
    undo.add(restore, top = 12)
    return {
        val catalog = library.catalog
        count.text = getString(R.string.device_count, catalog?.rows?.size?.toString() ?: "…")
        val time = catalog?.backupTime ?: 0L
        restore.isEnabled = time > 0
        restore.alpha = if (time > 0) 1f else 0.6f
        restore.text = if (time > 0) "Вернуть список от " + stamp(time) else "Пока нет копии"
    }
}

@Suppress("DEPRECATION")
fun MainActivity.pickBackup() {
    val open = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "*/*"
        addCategory(Intent.CATEGORY_OPENABLE)
    }
    try { startActivityForResult(open, OPEN) } catch (_: RuntimeException) { toast("Нет приложения для выбора файла") }
}

@Suppress("DEPRECATION")
private fun MainActivity.createDocument(code: Int) {
    if (library.catalog?.rows.isNullOrEmpty()) return toast("Пока нет фраз для экспорта")
    val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date())
    val ext = if (code == CSV) "csv" else "json"
    val create = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        type = if (code == CSV) "text/csv" else "application/json"
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_TITLE, "TextFlip_$date.$ext")
    }
    try { startActivityForResult(create, code) } catch (_: RuntimeException) { toast("Нет приложения для сохранения") }
}

fun MainActivity.backupDocument(code: Int, uri: Uri) {
    if (uri.scheme != "content") return toast("Выберите файл через системное меню")
    val resolver = applicationContext.contentResolver
    if (code == OPEN) {
        library.io({
            resolver.openInputStream(uri)?.use(Backups::read) ?: throw IOException()
        }) { result ->
            if (alive) result.fold({ preview(it) }, { report(it) })
        }
    } else if (code == CSV || code == JSON) {
        // The SQLite cache is loaded asynchronously after a process restart.
        val rows = library.catalog?.rows
        if (rows.isNullOrEmpty()) return toast("База не готова. Повторите экспорт.")
        library.io({
            val text = if (code == CSV) Backups.csv(rows) else Backups.json(rows)
            resolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: throw IOException()
        }) { result ->
            if (alive) result.fold({ toast("Экспортировано фраз • " + rows.size) }, { report(it) })
        }
    }
}

private fun MainActivity.preview(backup: Backup) {
    val old = library.catalog?.rows?.associateBy { it.id } ?: return toast("База недоступна")
    val newCount = backup.rows.count { it.id !in old }
    val same = backup.rows.count { p -> old[p.id]?.let {
        if (backup.json) it == p else it.key == p.key && it.body == p.body && it.extra == p.extra
    } == true }
    val changed = backup.rows.size - newCount - same
    val summary = "Всего " + backup.rows.size + "  ·  Новых $newCount\nС изменениями $changed  ·  Совпадают $same"
    val choices = arrayOf("Только новые", "Добавить и обновить", "Заменить весь список")
    var mode = ImportMode.ADD
    AlertDialog.Builder(this).setCustomTitle(label(summary, 16, fg, true).apply { pad(22, 18) })
        .setSingleChoiceItems(choices, 0) { _, i -> mode = ImportMode.entries[i] }
        .setNegativeButton("Отмена", null)
        .setPositiveButton("Импорт") { _, _ ->
            when {
                mode == ImportMode.REPLACE && old.isNotEmpty() -> confirm(
                    "Заменить весь список?", "Останутся только фразы из файла. Предыдущий список будет сохранён.", "Заменить"
                ) { applyBackup(backup, mode) }
                mode == ImportMode.ADD && newCount == 0 -> toast("Новых сокращений нет")
                else -> applyBackup(backup, mode)
            }
        }.show()
}

private fun MainActivity.applyBackup(backup: Backup?, mode: ImportMode) {
    library.applyImport(backup, mode) { error ->
        if (alive) {
            if (error == null) {
                toast("Готово. Фраз в базе • " + library.catalog?.rows?.size)
                showAll()
            } else report(error)
        }
    }
}
