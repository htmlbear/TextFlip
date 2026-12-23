package com.htmlbear.textflip

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.accessibilityservice.InputMethod
import android.content.*
import android.content.res.Configuration
import android.os.*
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.*
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.*

/** Only main-thread state. No persisted "connected" flag that can survive a process kill. */
object Health {
    var service: FlipService? = null
    var connectionChanged: (() -> Unit)? = null
    var connectedAt = 0L
    var lastInput = 0L
    var lastWrite = 0L
    var lastIssue: String? = null
    var lastCheck = 0L
    val connected get() = service?.responds() == true
}

private data class Target(val node: AccessibilityNodeInfo, val editor: Editor, val app: String)

@Suppress("DEPRECATION")
private fun AccessibilityNodeInfo.release() {
    if (Build.VERSION.SDK_INT < 33) recycle()
}

class FlipService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val popup by lazy { Popup(this) { dismiss() } }
    private var target: Target? = null
    private var pending: Runnable? = null
    private var registered = false
    private var options = Options()
    private var allowedOnly = false
    private var packages = emptySet<String>()
    private var enabled = true
    private var echo: Editor? = null
    private var echoWindow = -1
    private val forgetEcho = Runnable { echo = null }
    private val timeout = Runnable { dismiss() }
    private val verify = Runnable {
        // A fast unlock can be followed by immediate typing. Keep that live request intact.
        if (target == null && waiting == null) restore()
    }
    private var waiting: AccessibilityNodeInfo? = null
    private var retry: Runnable? = null
    private var fallback: Runnable? = null
    private var lastCursor = -1
    private var lastEditorApp = ""
    private var lastSignal = 0L
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handler.removeCallbacks(verify)
            clearEditor()
            if (intent.action != Intent.ACTION_SCREEN_OFF) handler.postDelayed(verify, 600)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Health.service = this
        Health.connectedAt = System.currentTimeMillis()
        if (!registered) {
            try {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, RECEIVER_NOT_EXPORTED)
                else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(screen, filter)
                registered = true
            } catch (_: RuntimeException) { problem("Недоступны события разблокировки") }
        }
        restore()
        Health.connectionChanged?.invoke()
    }

    fun responds(): Boolean = try { serviceInfo != null } catch (_: RuntimeException) { false }

    fun configure() {
        clearEditor()
        val p = prefs
        options = Options(p.getInt("min", 2), p.getBoolean("calc", true), p.getBoolean("preview", true),
            p.getInt("decimals", 6), p.getBoolean("grouping", false), p.getBoolean("space", true))
        enabled = p.getBoolean("enabled", true)
        allowedOnly = p.getBoolean("allowOnly", false)
        packages = p.getStringSet(if (allowedOnly) "allow" else "deny", emptySet()).orEmpty().toSet()
    }

    /** Re-advertise the event filter on an existing system binding. Never edit secure settings. */
    fun restore(): Boolean {
        return try {
            configure()
            if (library.failed) library.reload()
            val info = serviceInfo ?: return false
            info.eventTypes = TYPE_VIEW_TEXT_CHANGED or TYPE_VIEW_TEXT_SELECTION_CHANGED or
                TYPE_VIEW_FOCUSED or TYPE_WINDOW_STATE_CHANGED or TYPE_WINDOWS_CHANGED
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            if (Build.VERSION.SDK_INT >= 33) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
            }
            info.notificationTimeout = 0
            serviceInfo = info
            Health.lastCheck = System.currentTimeMillis()
            true
        } catch (_: RuntimeException) {
            problem("Система не подтвердила подключение службы")
            false
        }
    }

    fun problem(description: String) { Health.lastIssue = description }

    private fun unlocked() = getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun permitted(app: String) = enabled && app.isNotBlank() &&
        (app == packageName || (app in packages) == allowedOnly)

    private fun readable(n: AccessibilityNodeInfo, app: String): Boolean {
        if (n.packageName?.toString() != app || !permitted(app) || !n.isEditable || !n.isEnabled ||
            !n.isFocused || !n.isVisibleToUser || n.isPassword || n.isShowingHintText ||
            passwordType(n.inputType)) return false
        if (Build.VERSION.SDK_INT >= 34 && n.isAccessibilityDataSensitive) return false
        if (app == packageName && n.viewIdResourceName != "$packageName:id/test_input") return false
        return true
    }

    private fun snapshot(n: AccessibilityNodeInfo, app: String): Editor? {
        if (!readable(n, app)) return null
        val end = n.textSelectionEnd
        if (end < 1 || n.textSelectionStart != end) return null
        val text = n.text ?: return null
        if (end > text.length || text.length > 64000) return null
        return Editor(text.toString(), end)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        try {
            when (event.eventType) {
                TYPE_WINDOW_STATE_CHANGED, TYPE_VIEW_FOCUSED -> {
                    val window = target?.node?.windowId ?: waiting?.windowId
                    if (event.eventType == TYPE_VIEW_FOCUSED ||
                        (window != null && event.windowId != window && event.packageName?.toString() != packageName)
                    ) clearEditor()
                }
                TYPE_WINDOWS_CHANGED -> {
                    if (target != null && event.windowChanges and
                        (WINDOWS_CHANGE_ACTIVE or WINDOWS_CHANGE_FOCUSED or WINDOWS_CHANGE_REMOVED) != 0) {
                        val active = findFocus(FOCUS_INPUT)
                        try {
                            if (active != target?.node || !unlocked()) clearEditor()
                        } finally { active?.release() }
                    }
                }
                TYPE_VIEW_TEXT_CHANGED, TYPE_VIEW_TEXT_SELECTION_CHANGED -> receive(event)
                else -> Unit
            }
        } catch (_: RuntimeException) {
            clearEditor()
            problem("Поле ввода временно недоступно")
        }
    }

    private fun receive(event: AccessibilityEvent) {
        val app = event.packageName?.toString().orEmpty()
        if (event.isPassword || !permitted(app) || !unlocked()) {
            clearEditor()
            return
        }
        val changed = event.eventType == TYPE_VIEW_TEXT_CHANGED
        if (changed) cancelRetry()
        val node = event.source ?: findFocus(FOCUS_INPUT) ?: return dismiss()
        if (node.windowId != event.windowId) {
            node.release()
            return dismiss()
        }
        // Some keyboards send TEXT_CHANGED before the cursor catches up. Keep just one
        // short-lived request for that editor. Never infer a typed command from movement alone.
        if (!changed && waiting != null && waiting != node) cancelRetry()
        if (!changed && waiting == node) {
            node.release()
            return
        }
        val addedEnd = if (changed && event.addedCount > 0 && event.fromIndex >= 0)
            event.fromIndex + event.addedCount else -1
        process(node, app, addedEnd, changed, canRetry = true)
    }

    private fun cancelRetry() {
        retry?.let(handler::removeCallbacks)
        retry = null
        waiting?.release()
        waiting = null
    }

    private fun process(node: AccessibilityNodeInfo, app: String, addedEnd: Int, changed: Boolean, canRetry: Boolean) {
        var retained = false
        try {
            if (canRetry && addedEnd > 0 && node.textSelectionEnd != addedEnd &&
                readable(node, app) && node.text?.length == addedEnd) {
                dismiss()
                cancelRetry()
                val original = node.text.toString()
                waiting = node
                retained = true
                val job = Runnable {
                    if (waiting !== node) return@Runnable
                    waiting = null
                    retry = null
                    val valid = runCatching {
                        unlocked() && node.refresh() && readable(node, app) && node.text?.toString() == original
                    }.getOrDefault(false)
                    if (valid) {
                        try { process(node, app, addedEnd, changed, false) }
                        catch (_: RuntimeException) { clearEditor() }
                    } else node.release()
                }
                retry = job
                handler.postDelayed(job, 55)
                return
            }
            val editor = snapshot(node, app) ?: return dismiss()
            lastSignal = SystemClock.uptimeMillis()
            lastCursor = editor.cursor
            lastEditorApp = app
            Health.lastInput = System.currentTimeMillis()
            if (echoWindow == node.windowId && echo?.text == editor.text) return dismiss()
            val typed = changed && addedEnd == editor.cursor
            if (!changed && target?.node == node && target?.editor == editor) return
            val index = library.catalog?.index ?: return dismiss()
            val proposal = index.suggest(editor.text, editor.cursor, options, typed) ?: return dismiss()
            resetTarget()
            val t = Target(node, editor, app)
            target = t
            retained = true
            handler.postDelayed(timeout, 30000)
            val auto = proposal.automatic
            if (auto == null) {
                popup.show(proposal.items) { choice -> insert(t, proposal.from, choice) }
            } else {
                popup.hide()
                val job = Runnable { if (target === t) insert(t, proposal.from, auto) }
                pending = job
                if (proposal.delayMs > 0) handler.postDelayed(job, proposal.delayMs) else job.run()
            }
        } finally {
            if (!retained) node.release()
        }
    }

    // Android 13+: separate selection notifications can still arrive when an app drops
    // accessibility text events. Re-query focus once, without touching the IME connection.
    // The fallback is display-only. It must never authorize a replacement.
    @android.annotation.TargetApi(33)
    override fun onCreateInputMethod(): InputMethod = object : InputMethod(this) {
        override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
                                       newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
            fallback?.let(handler::removeCallbacks)
            val info = currentInputEditorInfo ?: return
            val app = info.packageName ?: return
            if (newSelEnd <= 0 || newSelStart != newSelEnd || !permitted(app) || passwordType(info.inputType)) return
            val job = Runnable {
                fallback = null
                if (waiting != null || !permitted(app) || Health.service !== this@FlipService) return@Runnable
                if (app == lastEditorApp && lastCursor == newSelEnd &&
                    SystemClock.uptimeMillis() - lastSignal < 350) return@Runnable
                try {
                    if (!unlocked()) return@Runnable
                    val n = findFocus(FOCUS_INPUT) ?: return@Runnable
                    if (n.textSelectionEnd == newSelEnd && n.packageName?.toString() == app)
                        process(n, app, -1, changed = false, canRetry = false)
                    else n.release()
                } catch (_: RuntimeException) { clearEditor() }
            }
            fallback = job
            handler.postDelayed(job, 100)
        }

        override fun onFinishInput() {
            super.onFinishInput()
            clearEditor()
        }
    }

    /** One write, on an identically focused and freshly re-read editor. No paste or send fallback. */
    private fun insert(t: Target, from: Int, choice: Choice) {
        if (target !== t) return
        try {
            if (!unlocked() || !permitted(t.app)) return
            val n = t.node
            val focus = findFocus(FOCUS_INPUT)
            try {
                if (focus != null && focus != n) return
            } finally { focus?.release() }
            if (!n.refresh() || snapshot(n, t.app) != t.editor) return
            val next = t.editor.replace(from, choice.value, n.maxTextLength)
            if (next == null) {
                toast("Текст не помещается в это поле")
                return
            }
            if (n.actionList.none { it.id == ACTION_SET_TEXT }) {
                unsupported()
                return
            }
            echo = next
            echoWindow = n.windowId
            handler.removeCallbacks(forgetEcho)
            handler.postDelayed(forgetEcho, 1200)
            val ok = n.performAction(ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next.text)
            })
            if (!ok) {
                echo = null
                unsupported()
                return
            }
            if (n.refresh() && n.text?.toString() == next.text &&
                (n.textSelectionStart != next.cursor || n.textSelectionEnd != next.cursor)) {
                n.performAction(ACTION_SET_SELECTION, Bundle().apply {
                    putInt(ACTION_ARGUMENT_SELECTION_START_INT, next.cursor)
                    putInt(ACTION_ARGUMENT_SELECTION_END_INT, next.cursor)
                })
            }
            choice.id?.let { library.used(it) }
            Health.lastWrite = System.currentTimeMillis()
            Health.lastIssue = null
        } catch (_: RuntimeException) {
            problem("Приложение не приняло вставку")
        } finally { dismiss() }
    }

    private fun unsupported() {
        problem("Поле не поддерживает замену текста")
        toast("Вставка недоступна. Используйте кнопку копирования.")
    }

    private fun resetTarget() {
        pending?.let { handler.removeCallbacks(it) }
        pending = null
        handler.removeCallbacks(timeout)
        target?.node?.release()
        target = null
    }

    private fun dismiss() {
        resetTarget()
        popup.hide()
    }

    private fun clearEditor() {
        cancelRetry()
        fallback?.let(handler::removeCallbacks)
        fallback = null
        lastEditorApp = ""
        lastCursor = -1
        dismiss()
        handler.removeCallbacks(forgetEcho)
        echo = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clearEditor()
    }

    override fun onInterrupt() {
        clearEditor()
        handler.removeCallbacks(verify)
        handler.postDelayed(verify, 350)
    }

    private fun disconnect() {
        if (Health.service === this) {
            Health.service = null
            Health.connectionChanged?.invoke()
        }
        handler.removeCallbacksAndMessages(null)
        clearEditor()
        if (registered) runCatching { unregisterReceiver(screen) }
        registered = false
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }
}
