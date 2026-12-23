package com.htmlbear.textflip

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class FlipApp : Application() {
    val library by lazy { Library(this) }
    override fun onCreate() {
        super.onCreate()
        library.reload()
    }
}

val Context.library: Library get() = (applicationContext as FlipApp).library
val Context.prefs get() = getSharedPreferences("settings", Context.MODE_PRIVATE)

private class Database(context: Context) : SQLiteOpenHelper(context, "textflip.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        for (table in listOf("phrases", "previous")) {
            db.execSQL("""CREATE TABLE $table (
                id TEXT PRIMARY KEY, shortcut TEXT NOT NULL, body TEXT NOT NULL, extra TEXT NOT NULL,
                mode TEXT NOT NULL, favorite INTEGER NOT NULL, enabled INTEGER NOT NULL, uses INTEGER NOT NULL)""")
        }
        db.execSQL("CREATE TABLE state (backup_time INTEGER NOT NULL)")
        db.execSQL("INSERT INTO state VALUES(0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Нет миграции для версии $oldVersion")
}

private fun SQLiteDatabase.rows(table: String = "phrases"): List<Phrase> =
    rawQuery("SELECT shortcut,body,extra,mode,favorite,enabled,uses FROM $table ORDER BY rowid", null).use { c ->
        buildList {
            while (c.moveToNext()) add(Phrase(c.getString(0), c.getString(1), c.getString(2),
                Mode.valueOf(c.getString(3)), c.getInt(4) != 0, c.getInt(5) != 0, c.getInt(6)))
        }
    }

private fun SQLiteDatabase.add(p: Phrase) {
    insertOrThrow("phrases", null, ContentValues().apply {
        put("id", p.id); put("shortcut", p.key); put("body", p.body); put("extra", p.extra)
        put("mode", p.mode.name); put("favorite", p.favorite); put("enabled", p.enabled); put("uses", p.uses)
    })
}

data class Catalog(val rows: List<Phrase>, val backupTime: Long) {
    val index = PhraseIndex(rows)
}

class Library(context: Context) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val helper = Database(context)
    private val listeners = mutableSetOf<() -> Unit>()
    var catalog: Catalog? = null
        private set
    var failed = false
        private set

    fun watch(callback: () -> Unit) { listeners.add(callback) }
    fun forget(callback: () -> Unit) { listeners.remove(callback) }

    fun <T> io(action: () -> T, done: (Result<T>) -> Unit) {
        worker.execute {
            val result = try { Result.success(action()) }
            catch (e: Exception) { Result.failure(e) }
            main.post { done(result) }
        }
    }

    private fun change(done: (Throwable?) -> Unit, block: SQLiteDatabase.() -> Unit) {
        io({
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                db.block()
                val time = db.rawQuery("SELECT backup_time FROM state", null).use { it.moveToFirst(); it.getLong(0) }
                val updated = Catalog(db.rows(), time)
                db.setTransactionSuccessful()
                updated
            } finally { db.endTransaction() }
        }) { result ->
            result.onSuccess { catalog = it }
            failed = catalog == null
            listeners.toList().forEach { it() }
            done(result.exceptionOrNull())
        }
    }

    internal fun closeForTest() {
        worker.submit { helper.close() }.get()
        worker.shutdown()
    }

    fun reload() = change({}) {}
    fun save(oldId: String?, phrase: Phrase, done: (Throwable?) -> Unit) = change(done) {
        val before = rows()
        val old = before.find { it.id == oldId }
        require(oldId == null || old != null) { "Запись уже удалена" }
        val updated = before.filterNot { it.id == oldId } + phrase.copy(uses = old?.uses ?: 0)
        checkSize(updated)
        if (oldId != null) delete("phrases", "id=?", arrayOf(oldId))
        add(updated.last())
    }

    fun remove(id: String, done: (Throwable?) -> Unit) = change(done) {
        delete("phrases", "id=?", arrayOf(id))
    }

    fun used(id: String) = change({}) {
        execSQL("UPDATE phrases SET uses=min(uses+1, 2147483647) WHERE id=?", arrayOf(id))
    }

    private fun checkSize(rows: List<Phrase>) {
        Backups.validate(rows)
        require(Backups.json(rows).toByteArray().size <= Backups.MAX_BYTES &&
            Backups.csv(rows).toByteArray().size <= Backups.MAX_BYTES) { "База превышает 8 МБ" }
    }

    // Swap within one transaction. Restoration itself can also be undone, even to an empty list.
    fun applyImport(backup: Backup?, mode: ImportMode, done: (Throwable?) -> Unit) = change(done) {
        val old = rows()
        val next = if (backup == null) {
            require(rawQuery("SELECT backup_time FROM state", null).use { it.moveToFirst(); it.getLong(0) } > 0)
            rows("previous")
        } else backup.merge(old, mode)
        checkSize(next)
        if (next != old) {
            delete("previous", null, null)
            execSQL("INSERT INTO previous SELECT * FROM phrases")
            execSQL("UPDATE state SET backup_time=?", arrayOf(System.currentTimeMillis()))
            delete("phrases", null, null)
            next.forEach { add(it) }
        }
    }
}
