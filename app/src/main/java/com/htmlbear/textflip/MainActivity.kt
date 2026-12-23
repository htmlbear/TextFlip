package com.htmlbear.textflip

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.*
import android.view.inputmethod.InputMethodManager
import android.widget.*

class MainActivity : Activity() {
    private lateinit var shell: LinearLayout
    private lateinit var page: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var badge: TextView
    private var tab = 0
    private var filter = ""
    private var editor: (() -> Bundle)? = null
    private var discard: (() -> Unit)? = null
    private var refresh: (() -> Unit)? = null
    private val connectionChanged: () -> Unit = {
        if (alive) {
            status()
            if (tab == 3) refresh?.invoke()
        }
    }
    private val watch: () -> Unit = {
        if (alive) refresh?.invoke()
    }
    val alive get() = !isFinishing && !isDestroyed

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT in 30..34) window.setDecorFitsSystemWindows(false)
        shell = box()
        if (Build.VERSION.SDK_INT >= 30) {
            shell.setOnApplyWindowInsetsListener { v, w ->
                val bars = w.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                w
            }
        }
        val header = box(true).apply { pad(18, 8) }
        header.add(ImageView(this).apply { setImageResource(R.drawable.ic_launcher) }, width = dp(34), height = dp(34))
        header.flex(label("TextFlip", 23, fg, true).apply { pad(10, 0) })
        badge = label("", 13, accent, true).apply {
            minHeight = dp(40)
            gravity = Gravity.CENTER
            pad(12, 4)
            action(tint, 20) { if (editor == null) open(3) }
        }
        header.add(badge)
        shell.add(header)
        page = FrameLayout(this)
        shell.flex(page)
        nav = box(true).apply { setBackgroundColor(paper); pad(6, 6) }
        shell.add(nav)
        setContentView(shell)
        filter = state?.getString("filter").orEmpty()
        open(state?.getInt("tab") ?: intent.getIntExtra("tab", 0))
        state?.getBundle("editor")?.let { edit(null, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra("tab") && editor == null) open(intent.getIntExtra("tab", 0))
    }

    override fun onStart() {
        super.onStart()
        library.watch(watch)
        Health.connectionChanged = connectionChanged
    }

    override fun onResume() {
        super.onResume()
        status()
        refresh?.invoke()
    }

    override fun onStop() {
        if (Health.connectionChanged === connectionChanged) Health.connectionChanged = null
        library.forget(watch)
        super.onStop()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putInt("tab", tab)
        out.putString("filter", filter)
        out.putBundle("editor", editor?.invoke())
        super.onSaveInstanceState(out)
    }

    @Deprecated("Compatibility with API 29")
    override fun onBackPressed() {
        if (discard != null) discard?.invoke()
        else if (tab != 0) open(0)
        else { @Suppress("DEPRECATION") super.onBackPressed() }
    }

    fun status() {
        val ok = Health.connected
        badge.text = when {
            !prefs.getBoolean("enabled", true) -> "На паузе"
            ok -> "●  На связи"
            else -> "Подключить"
        }
        badge.setTextColor(if (ok) accent else danger)
    }

    fun showAll() { filter = ""; open(0) }

    fun open(number: Int) {
        currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
        editor = null
        discard = null
        refresh = null
        page.removeAllViews()
        nav.visibility = View.VISIBLE
        nav.removeAllViews()
        tab = number.coerceIn(0, 3)
        val titles = listOf("Фразы", "Копии", "Настройки", "Служба")
        titles.forEachIndexed { index, title ->
            nav.flex(label(title, 13, if (tab == index) accent else muted, true).apply {
                minHeight = dp(48)
                gravity = Gravity.CENTER
                action(if (tab == index) tint else Color.TRANSPARENT) { open(index) }
            })
        }
        status()
        if (tab == 0) phrases() else {
            val contents = scrollPage()
            when (tab) {
                1 -> refresh = backupPage(contents)
                2 -> settingsPage(contents)
                3 -> refresh = servicePage(contents)
            }
        }
        refresh?.invoke()
    }

    private fun scrollPage(): LinearLayout {
        page.removeAllViews()
        val contents = box().apply { pad(16, 8) }
        page.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(contents)
        }, MATCH, MATCH)
        return contents
    }

    private fun phrases() {
        val root = box().apply { pad(16, 0) }
        page.addView(root, MATCH, MATCH)
        val bar = box(true)
        val title = label("Фразы", 24, fg, true)
        bar.flex(title)
        bar.add(button("＋  Добавить", true) {
            if (library.catalog != null) edit(null) else library.reload()
        })
        root.add(bar, top = 8)
        val search = field("Поиск по сокращению или тексту").apply {
            setText(filter)
            setSelection(text.length)
        }
        root.add(search, top = 12)
        val list = ListView(this).apply {
            divider = null
            dividerHeight = dp(8)
            clipToPadding = false
            pad(0, 10)
        }
        val empty = box().apply { gravity = Gravity.CENTER; pad(14) }
        val message = label("", 16, muted).apply { gravity = Gravity.CENTER }
        empty.add(message)
        val start = button("Импортировать CSV") {
            if (library.failed) library.reload() else pickBackup()
        }
        empty.add(start, top = 14)
        val stack = FrameLayout(this)
        stack.addView(list)
        stack.addView(empty)
        root.flex(stack)
        val entries = PhraseAdapter(this)
        list.adapter = entries
        list.emptyView = empty
        list.setOnItemClickListener { _, _, position, _ -> edit(entries.getItem(position)) }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val phrase = entries.getItem(position)
            AlertDialog.Builder(this).setTitle(phrase.key).setItems(
                arrayOf("Редактировать", "Копировать", "Удалить")
            ) { _, which ->
                when (which) {
                    0 -> edit(phrase)
                    1 -> copyPhrase(phrase.body)
                    2 -> deletePhrase(phrase.id, phrase.key)
                }
            }.show()
            true
        }
        refresh = {
            val all = library.catalog?.rows
            val rows = all.orEmpty().filter {
                it.key.contains(filter, true) || it.body.contains(filter, true)
            }.sortedWith(compareByDescending<Phrase> { it.favorite }.thenBy { it.id })
            title.text = getString(R.string.count, rows.size)
            entries.rows = rows
            entries.notifyDataSetChanged()
            message.text = when {
                library.failed -> "Не удалось открыть базу"
                all == null -> "Загружаем фразы…"
                all.isEmpty() -> "Создайте первое сокращение или перенесите свои фразы из Texpand."
                else -> "Совпадений нет"
            }
            start.text = if (library.failed) "Повторить" else "Импортировать CSV"
            start.visibility = if (library.failed || all?.isEmpty() == true) View.VISIBLE else View.GONE
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filter = s.toString()
                refresh?.invoke()
            }
        })
    }

    private fun edit(original: Phrase?, state: Bundle? = null) {
        refresh = null
        nav.visibility = View.GONE
        val root = scrollPage()
        val oldId = original?.id ?: state?.getString("id")
        val key = field("Например, ппр").apply { setText(state?.getString("key") ?: original?.key.orEmpty()) }
        val body = field("Текст для вставки", true).apply { setText(state?.getString("body") ?: original?.body.orEmpty()) }
        val extra = state?.getString("extra") ?: original?.extra.orEmpty()
        val mode = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, Mode.entries.map { it.label })
            setSelection(state?.getInt("mode") ?: original?.mode?.ordinal ?: 0)
            minimumHeight = dp(48)
        }
        val favorite = CheckBox(this).apply {
            text = "В избранном"
            isChecked = state?.getBoolean("favorite") ?: original?.favorite ?: false
        }
        val enabled = CheckBox(this).apply {
            text = "Использовать в подсказках"
            isChecked = state?.getBoolean("enabled") ?: original?.enabled ?: true
        }
        fun read() = Phrase(key.text.toString().trim(), body.text.toString(), extra,
            Mode.entries[mode.selectedItemPosition.coerceAtLeast(0)], favorite.isChecked, enabled.isChecked)
        val initial = read()
        editor = {
            Bundle().apply {
                val p = read()
                putString("id", oldId); putString("key", p.key); putString("body", p.body)
                putString("extra", p.extra); putInt("mode", p.mode.ordinal)
                putBoolean("favorite", p.favorite); putBoolean("enabled", p.enabled)
            }
        }
        discard = {
            if (read() == initial && state == null) open(0)
            else confirm("Выйти без сохранения?", "Изменения фразы будут потеряны.", "Выйти") { open(0) }
        }
        root.add(label(if (oldId == null) "Новая фраза" else "Редактирование", 23, fg, true))
        root.add(label("Сокращение", 14, muted), top = 16)
        root.add(key, top = 5)
        root.add(label("Фраза", 14, muted), top = 12)
        root.add(body, top = 5)
        root.add(label("Как вставлять", 14, muted), top = 12)
        root.add(mode)
        root.add(favorite)
        root.add(enabled)
        val actions = box(true)
        actions.add(button("Отмена") { discard?.invoke() })
        actions.add(View(this), width = dp(10))
        lateinit var save: TextView
        save = button("Сохранить", true) {
            val p = read()
            try { p.checked() } catch (e: IllegalArgumentException) {
                toast(e.message.orEmpty())
                return@button
            }
            if (p.id != oldId && library.catalog?.rows?.any { it.id == p.id } == true) {
                key.error = "Сокращение уже существует"
                return@button
            }
            save.isEnabled = false
            library.save(oldId, p) { error ->
                if (alive) {
                    save.isEnabled = true
                    if (error == null) { filter = ""; open(0) } else report(error)
                }
            }
        }
        actions.flex(save)
        root.add(actions, top = 10)
        if (oldId != null) root.add(button("Удалить фразу") {
            deletePhrase(oldId, original?.key ?: oldId)
        }.apply { setTextColor(danger); background = null }, top = 8)
    }

    private fun deletePhrase(id: String, key: String) {
        confirm("Удалить «$key»?", "Фраза исчезнет из списка и подсказок.", "Удалить") {
            library.remove(id) { error -> if (alive) {
                if (error == null) open(0) else report(error)
            } }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) data?.data?.let { backupDocument(requestCode, it) }
    }
}

private class PhraseAdapter(val ctx: MainActivity) : BaseAdapter() {
    var rows = emptyList<Phrase>()
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convert: View?, parent: ViewGroup): View = with(ctx) {
        val row = convert as? LinearLayout ?: box().apply {
            background = round(paper)
            pad(16, 12)
            add(label("", 17, accent, true))
            add(label("", 15, fg).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, top = 4)
        }
        val p = getItem(position)
        row.alpha = if (p.enabled) 1f else 0.6f
        (row.getChildAt(0) as TextView).text = getString(R.string.phrase_title,
            if (p.favorite) "★  " else "", p.key, if (p.enabled) "" else "  ·  выключено")
        (row.getChildAt(1) as TextView).text = p.body
        row
    }
}

fun MainActivity.field(placeholder: String, multi: Boolean = false) = EditText(this).apply {
    hint = placeholder
    background = round(paper, 12).also { it.setStroke(dp(1), line) }
    textSize = 16f
    setTextColor(fg)
    setHintTextColor(muted)
    isSingleLine = !multi
    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
        if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
    if (multi) { minLines = 5; maxLines = 12; gravity = Gravity.TOP or Gravity.START }
    minHeight = dp(if (multi) 144 else 50)
    pad(14, 12)
}

fun MainActivity.confirm(title: String, message: String, yes: String, action: () -> Unit) {
    AlertDialog.Builder(this).setTitle(title).setMessage(message).setNegativeButton("Отмена", null)
        .setPositiveButton(yes) { _, _ -> action() }.show()
}

fun MainActivity.report(error: Throwable) {
    val message = when (error) {
        is IllegalArgumentException -> error.message?.take(160)
        is java.nio.charset.CharacterCodingException -> "Нужен файл в кодировке UTF-8."
        is java.io.IOException -> "Проверьте доступ к файлу и свободное место."
        else -> null
    }
    AlertDialog.Builder(this).setTitle("Операция не выполнена")
        .setMessage(message ?: "Проверьте формат файла, доступ к хранилищу и свободное место.")
        .setPositiveButton("Понятно", null).show()
}
