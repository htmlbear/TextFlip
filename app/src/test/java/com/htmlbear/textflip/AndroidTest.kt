package com.htmlbear.textflip

import android.os.Looper
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService
import android.view.inspector.WindowInspector
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityRecord
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class AndroidTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())

    @After fun close() {
        app.library.closeForTest()
        main.idle()
    }

    private fun waitFor(predicate: () -> Boolean) {
        repeat(300) {
            main.idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        fail("No callback from SQLite worker")
    }

    private fun write(action: ((Throwable?) -> Unit) -> Unit) {
        var complete = false
        action { error -> assertNull(error); complete = true }
        waitFor { complete }
    }

    @Test fun sqliteImportRollbackAndCrud() {
        val db = app.library
        waitFor { db.catalog != null }
        val original = Phrase("дом", "a\nb", favorite = true)
        val second = Phrase("друг", "c")
        write { db.save(null, original, it) }
        write { db.applyImport(Backup(listOf(second), false), ImportMode.REPLACE, it) }
        assertEquals(listOf(second), db.catalog?.rows)
        write { db.applyImport(null, ImportMode.REPLACE, it) }
        assertEquals(listOf(original), db.catalog?.rows)
        write { db.save(original.id, second, it) }
        assertEquals(listOf(second), db.catalog?.rows)
        write { db.remove(second.id, it) }
        assertTrue(db.catalog!!.rows.isEmpty())
    }

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()

    @Test fun screensAndEditor() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        waitFor { activity.library.catalog != null }
        fun views() = activity.window.decorView.all()
        fun tap(name: String) {
            assertTrue(views().filterIsInstance<TextView>().first { it.text.toString().contains(name) }.performClick())
        }
        tap("Добавить")
        val fields = views().filterIsInstance<EditText>()
        fields.first().setText("тест")
        fields.last().setText("Значение")
        tap("Сохранить")
        waitFor { activity.library.catalog!!.rows.any { it.key == "тест" } }
        for (tab in 1..3) activity.open(tab)
        assertNotNull(activity.findViewById<EditText>(R.id.test_input))
        controller.pause().stop().destroy()
    }

    @Suppress("DEPRECATION")
    private fun event(value: String, password: Boolean = false, cursor: Int = value.length, write: (String) -> Unit): AccessibilityEvent {
        val node = AccessibilityNodeInfo.obtain(View(app)).apply {
            packageName = "example.editor"
            isEditable = true
            isEnabled = true
            isVisibleToUser = true
            isFocused = true
            isPassword = password
            text = value
            setTextSelection(cursor, cursor)
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
        }
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(node).setOnPerformActionListener { action, args ->
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT)
                write(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString())
            true
        }
        return AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED).apply {
            packageName = "example.editor"
            addedCount = 1
            fromIndex = value.length - 1
            val record = Shadow.extract<ShadowAccessibilityRecord>(this)
            record.setSourceNode(node)
            record.setWindowId(node.windowId)
        }
    }

    @Test fun popupPreviewAndInsertion() {
        val ctrl = Robolectric.buildService(FlipService::class.java).create()
        val service = ctrl.get()
        service.configure()
        write { app.library.save(null, Phrase("ддд", "Добрый день"), it) }
        val writes = mutableListOf<String>()
        service.onAccessibilityEvent(event("дд") { writes.add(it) })
        main.idle()
        fun title() = WindowInspector.getGlobalWindowViews().flatMap { it.all() }
            .filterIsInstance<TextView>().firstOrNull { it.text.toString() == "ддд" }
        assertNotNull(Health.lastIssue, title())
        val row = title()!!.parent as View
        assertTrue(row.performLongClick())
        assertTrue((title()!!.parent as View).performClick())
        assertEquals(listOf("Добрый день"), writes)
        assertNull(title())
        ctrl.destroy()
    }

    @Test @Config(shadows = [TileShadow::class])
    fun disconnectedTileOpensStatus() {
        val ctrl = Robolectric.buildService(RepairTile::class.java).create()
        val tile = ctrl.get()
        tile.onClick()
        val shadow = Shadow.extract<TileShadow>(tile)
        assertEquals(if (Build.VERSION.SDK_INT >= 34) "pending" else "intent", shadow.route)
        ctrl.destroy()
    }

    @Test fun lateCursorAndInterruption() {
        val ctrl = Robolectric.buildService(FlipService::class.java).create()
        val service = ctrl.get()
        service.configure()
        write { app.library.save(null, Phrase("дд", "Добрый день"), it) }
        val writes = mutableListOf<String>()
        val late = event("дд ", cursor = 2) { writes.add(it) }
        service.onAccessibilityEvent(late)
        val waiting = FlipService::class.java.getDeclaredField("waiting").apply { isAccessible = true }
        val node = waiting.get(service) as AccessibilityNodeInfo
        node.setTextSelection(3, 3)
        main.idleFor(Duration.ofMillis(70))
        assertEquals(listOf("Добрый день"), writes)
        service.onAccessibilityEvent(event("дд ", cursor = 2) { writes.add(it) })
        service.onInterrupt()
        main.idleFor(Duration.ofMillis(70))
        assertEquals(1, writes.size)
        ctrl.destroy()
    }

    @Test fun serviceInsertionAndCancellation() {
        val ctrl = Robolectric.buildService(FlipService::class.java).create()
        val service = ctrl.get()
        service.configure()
        write { app.library.save(null, Phrase("дд", "Добрый день"), it) }
        val writes = mutableListOf<String>()
        fun send(s: String, password: Boolean = false) =
            service.onAccessibilityEvent(event(s, password) { writes.add(it) })
        send("дд ", true)
        assertTrue(writes.isEmpty())
        send("Ввод дд ")
        assertEquals(listOf("Ввод Добрый день"), writes)
        send("1+1==")
        send("1+1===")
        main.idleFor(Duration.ofMillis(600))
        assertEquals(listOf("Ввод Добрый день", "2"), writes)
        send("1+1==")
        service.onInterrupt()
        main.idleFor(Duration.ofMillis(600))
        assertEquals(2, writes.size)
        send("1+1==")
        main.idleFor(Duration.ofMillis(600))
        assertEquals("1+1=2", writes.last())
        app.prefs.edit().putBoolean("allowOnly", true).apply()
        service.configure()
        send("дд ")
        assertEquals(3, writes.size)
        ctrl.destroy()
    }
}

@Implements(TileService::class)
class TileShadow : org.robolectric.shadows.ShadowService() {
    var route = ""
    @Implementation fun isLocked() = false
    @Implementation fun startActivityAndCollapse(intent: Intent) {
        assertEquals(3, intent.getIntExtra("tab", 0))
        route = "intent"
    }
    @Implementation(minSdk = 34) fun startActivityAndCollapse(intent: PendingIntent) {
        assertEquals(3, shadowOf(intent).savedIntent.getIntExtra("tab", 0))
        route = "pending"
    }
}
