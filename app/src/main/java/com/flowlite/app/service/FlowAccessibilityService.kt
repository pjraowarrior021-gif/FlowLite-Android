package com.flowlite.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.flowlite.app.data.FlowStore
import com.flowlite.app.engine.StyleProfiles
import com.flowlite.app.model.BubbleVisibilityMode

/**
 * AccessibilityService providing:
 * 1) Focused non-sensitive input field detection + keyboard-visibility tracking.
 * 2) Banking/UPI app & OTP/PIN/CVV/card/password kill-switch via SensitiveFieldDetector.
 * 3) FieldTargetSnapshot (package, windowId, viewId, chat-header screenSignature) checked
 *    at insert time to catch switching chats that share one EditText view ID.
 * 4) Hosting the native floating bubble as TYPE_ACCESSIBILITY_OVERLAY (no SYSTEM_ALERT_WINDOW).
 * 5) Android 13+ InputMethod.commitText() first, ACTION_SET_TEXT fallback #2, and sensitive
 *    Clipboard + ACTION_PASTE fallback #3 (never clears a clipboard we could not read).
 * 6) Undo Last Insert support.
 */
class FlowAccessibilityService : AccessibilityService() {

    enum class InsertOutcome {
        INSERTED_IME,
        INSERTED_SET_TEXT,
        INSERTED_PASTE,
        BLOCKED_TARGET_CHANGED,
        BLOCKED_SENSITIVE,
        FAILED
    }

    companion object {
        const val ACTION_FIELD_STATE = "com.flowlite.app.FIELD_STATE"
        const val ACTION_FOCUS_CHANGED_ABORT = "com.flowlite.app.FOCUS_CHANGED_ABORT"
        const val EXTRA_SHOW_BUBBLE = "extra_show_bubble"
        const val EXTRA_PACKAGE = "extra_package"
        const val EXTRA_BLOCKED_REASON = "extra_blocked_reason"
        private const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

        @Volatile
        var instance: FlowAccessibilityService? = null
            private set

        @Volatile
        var lastFocusedPackage: String = ""
            private set
    }

    private lateinit var store: FlowStore
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastFocusedNode: AccessibilityNodeInfo? = null
    private var lastTargetSnapshot: FieldTargetSnapshot? = null
    private var overlayWindowManager: WindowManager? = null
    private var attachedOverlayView: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = FlowStore(this)
        overlayWindowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
    }

    fun attachOverlayView(view: View, lp: WindowManager.LayoutParams): Boolean {
        detachOverlayView()
        lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        return runCatching {
            val wm = overlayWindowManager ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also {
                overlayWindowManager = it
            }
            wm.addView(view, lp)
            attachedOverlayView = view
            true
        }.getOrDefault(false)
    }

    fun updateOverlayLayout(view: View, lp: WindowManager.LayoutParams) {
        if (attachedOverlayView === view) {
            runCatching { overlayWindowManager?.updateViewLayout(view, lp) }
        }
    }

    fun detachOverlayView() {
        val v = attachedOverlayView ?: return
        attachedOverlayView = null
        runCatching { overlayWindowManager?.removeView(v) }
    }

    /**
     * Captures the currently focused editable field snapshot (package, window, viewId,
     * and hashed chat/header signature) for comparison immediately before insertion.
     */
    fun captureCurrentTargetSnapshot(): FieldTargetSnapshot? {
        val root = rootInActiveWindow ?: return lastTargetSnapshot
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return lastTargetSnapshot
        return buildSnapshot(focused, root)
    }

    private fun buildSnapshot(node: AccessibilityNodeInfo, root: AccessibilityNodeInfo?): FieldTargetSnapshot {
        val pkg = node.packageName?.toString().orEmpty().ifBlank { lastFocusedPackage }
        val viewId = node.viewIdResourceName.orEmpty()
        val windowId = node.windowId
        val headers = collectHeaderCandidates(root)
        val sig = FieldTargetSnapshot.computeScreenSignature(headers)
        return FieldTargetSnapshot(
            packageName = pkg,
            windowId = windowId,
            viewId = viewId,
            screenSignature = sig
        )
    }

    /**
     * Collects up to 4 short non-editable header/title labels from the top portion of the
     * active window solely to hash a screen signature (detects chat switches sharing a view ID).
     * Never stores or logs the raw strings.
     */
    private fun collectHeaderCandidates(root: AccessibilityNodeInfo?): List<String> {
        root ?: return emptyList()
        val results = mutableListOf<String>()
        val topThresholdPx = (resources.displayMetrics.heightPixels * 0.16f).toInt()
        val rect = android.graphics.Rect()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        var visited = 0
        while (stack.isNotEmpty() && visited < 48 && results.size < 4) {
            val (node, depth) = stack.removeFirst()
            visited++
            if (depth > 6) continue
            if (!node.isEditable && !node.isPassword) {
                val txt = node.text?.toString()?.trim().orEmpty()
                if (txt.length in 2..64) {
                    node.getBoundsInScreen(rect)
                    if (rect.top in 0..topThresholdPx) {
                        results.add(txt)
                    }
                }
            }
            val childCount = node.childCount.coerceAtMost(8)
            for (i in 0 until childCount) {
                node.getChild(i)?.let { stack.addLast(it to (depth + 1)) }
            }
        }
        return results
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName) return

        val settings = store.getSettings()
        val isBanking = settings.hideInBankingApps &&
            StyleProfiles.isBankingOrSensitiveApp(pkg, store.getExtraBlockedApps())

        if (isBanking) {
            val changed = lastFocusedPackage != pkg
            lastFocusedPackage = pkg
            lastFocusedNode = null
            lastTargetSnapshot = null
            if (changed) sendAbortBroadcast(pkg, "banking_guard")
            notifyOverlay(show = false, pkg = pkg, reason = "banking_guard")
            return
        }

        val keyboardOpen = isSoftKeyboardVisible()
        val mode = settings.bubbleVisibilityMode

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val root = rootInActiveWindow
                val source = event.source ?: root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (source != null && source.isEditable) {
                    if (isSensitiveInput(source)) {
                        lastFocusedNode = null
                        lastTargetSnapshot = null
                        sendAbortBroadcast(pkg, "sensitive_field")
                        notifyOverlay(show = false, pkg = pkg, reason = "sensitive_field")
                    } else {
                        val snapshot = buildSnapshot(source, root)
                        if (lastTargetSnapshot != null && !lastTargetSnapshot!!.matches(snapshot)) {
                            sendAbortBroadcast(pkg, "field_changed")
                        }
                        lastFocusedNode = source
                        lastTargetSnapshot = snapshot
                        lastFocusedPackage = pkg
                        val shouldShow = when (mode) {
                            BubbleVisibilityMode.ALWAYS -> true
                            BubbleVisibilityMode.INPUT_FOCUSED -> true
                            BubbleVisibilityMode.KEYBOARD_OPEN -> keyboardOpen
                        }
                        notifyOverlay(show = shouldShow, pkg = pkg, reason = "")
                    }
                }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val root = rootInActiveWindow
                val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val editableSafe = focused != null && focused.isEditable && !isSensitiveInput(focused)
                if (lastFocusedPackage.isNotEmpty() && pkg != lastFocusedPackage &&
                    event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    !pkg.contains("inputmethod") && !pkg.contains("gboard") && !pkg.contains("honeyboard")
                ) {
                    sendAbortBroadcast(pkg, "app_changed")
                    lastFocusedPackage = pkg
                }
                if (editableSafe && focused != null) {
                    val snapshot = buildSnapshot(focused, root)
                    if (lastTargetSnapshot != null && !lastTargetSnapshot!!.matches(snapshot)) {
                        sendAbortBroadcast(pkg, "window_or_chat_changed")
                    }
                    lastFocusedNode = focused
                    lastTargetSnapshot = snapshot
                }
                val shouldShow = when (mode) {
                    BubbleVisibilityMode.ALWAYS -> !isBanking
                    BubbleVisibilityMode.INPUT_FOCUSED -> editableSafe
                    BubbleVisibilityMode.KEYBOARD_OPEN -> editableSafe && keyboardOpen
                }
                notifyOverlay(
                    show = shouldShow,
                    pkg = pkg,
                    reason = if (focused != null && isSensitiveInput(focused)) "sensitive_field" else ""
                )
            }
        }
    }

    private fun isSoftKeyboardVisible(): Boolean {
        return runCatching {
            windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        }.getOrDefault(false)
    }

    private fun isSensitiveInput(node: AccessibilityNodeInfo): Boolean {
        return SensitiveFieldDetector.isSensitive(
            isPassword = node.isPassword,
            inputType = node.inputType,
            hintText = node.hintText?.toString(),
            viewIdResourceName = node.viewIdResourceName,
            contentDescription = node.contentDescription?.toString()
        )
    }

    private fun isBlockedAtInsertTime(target: AccessibilityNodeInfo): Boolean {
        if (isSensitiveInput(target)) return true
        val settings = store.getSettings()
        val targetPkg = target.packageName?.toString().orEmpty().ifBlank { lastFocusedPackage }
        if (settings.hideInBankingApps &&
            StyleProfiles.isBankingOrSensitiveApp(targetPkg, store.getExtraBlockedApps())
        ) {
            return true
        }
        return false
    }

    /**
     * Inserts cleaned text after verifying:
     * - Expected target snapshot (app, window, viewId, chat-header signature) still matches.
     * - Field is editable and not password/OTP/PIN/CVV/card/banking.
     *
     * Insertion order:
     * 1) Android 13+ Accessibility InputMethod.commitText() (via flagInputMethodEditor).
     * 2) Cursor-preserving ACTION_SET_TEXT.
     * 3) Sensitive Clipboard + ACTION_PASTE fallback (never clears an unreadable clipboard).
     */
    fun insertText(text: String, expectedTarget: FieldTargetSnapshot? = null): InsertOutcome {
        if (text.isEmpty()) return InsertOutcome.FAILED
        val root = rootInActiveWindow
        val target = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: lastFocusedNode
            ?: return InsertOutcome.FAILED
        if (!target.isEditable || isBlockedAtInsertTime(target)) {
            return InsertOutcome.BLOCKED_SENSITIVE
        }

        if (expectedTarget != null) {
            val currentSnapshot = buildSnapshot(target, root)
            if (!expectedTarget.matches(currentSnapshot)) {
                return InsertOutcome.BLOCKED_TARGET_CHANGED
            }
        }

        val current = target.text?.toString().orEmpty()
        val hintText = target.hintText?.toString().orEmpty()
        val effectiveCurrent = if (current == hintText) "" else current

        val selStart = target.textSelectionStart.takeIf { it >= 0 } ?: effectiveCurrent.length
        val selEnd = target.textSelectionEnd.takeIf { it >= 0 } ?: selStart
        val safeStart = minOf(selStart, selEnd).coerceIn(0, effectiveCurrent.length)
        val safeEnd = maxOf(selStart, selEnd).coerceIn(safeStart, effectiveCurrent.length)

        val needsLeadingSpace = safeStart > 0 &&
            !effectiveCurrent[safeStart - 1].isWhitespace() &&
            !text.startsWith("\n") &&
            text.firstOrNull() !in listOf('.', ',', '!', '?', ';', ':')

        val insertPayload = if (needsLeadingSpace) " $text" else text

        // Path 1: Android 13+ AccessibilityService InputMethod commitText()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val imeOk = runCatching {
                val ic = inputMethod?.currentInputConnection
                if (ic != null) {
                    ic.commitText(insertPayload, 1, null)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (imeOk) {
                store.saveUndoInsert(insertPayload, lastFocusedPackage)
                return InsertOutcome.INSERTED_IME
            }
        }

        // Path 2: Cursor-preserving ACTION_SET_TEXT
        val prefix = effectiveCurrent.substring(0, safeStart)
        val suffix = effectiveCurrent.substring(safeEnd)
        val merged = prefix + insertPayload + suffix
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged)
        }
        val setOk = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (setOk) {
            val newCursor = (prefix.length + insertPayload.length).coerceAtMost(merged.length)
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            store.saveUndoInsert(insertPayload, lastFocusedPackage)
            return InsertOutcome.INSERTED_SET_TEXT
        }

        // Path 3: Sensitive Clipboard + ACTION_PASTE fallback
        val pasted = pasteWithSafeClipboardRestore(target, insertPayload)
        return if (pasted) InsertOutcome.INSERTED_PASTE else InsertOutcome.FAILED
    }

    /**
     * Copies text to clipboard marked as sensitive (so Android 13+ hides it from preview popups).
     */
    fun copySensitiveToClipboard(text: String, label: String = "FlowLite-${System.nanoTime()}") {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text).apply {
            description.extras = PersistableBundle().apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                } else {
                    putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
                }
            }
        }
        cm.setPrimaryClip(clip)
    }

    private fun pasteWithSafeClipboardRestore(target: AccessibilityNodeInfo, payload: String): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // On Android 10+, background clipboard reads often return null. NEVER clear what we couldn't read!
        val previousClip: ClipData? = runCatching { cm.primaryClip }.getOrNull()
        val label = "FlowLite-${System.nanoTime()}"
        copySensitiveToClipboard(payload, label)
        val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (pasted) {
            store.saveUndoInsert(payload, lastFocusedPackage)
        }
        if (previousClip != null) {
            mainHandler.postDelayed({
                runCatching {
                    val currentClip = cm.primaryClip
                    val currentLabel = currentClip?.description?.label?.toString()
                    val currentText = currentClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    if (currentLabel == label && currentText == payload) {
                        cm.setPrimaryClip(previousClip)
                    }
                }
            }, 450L)
        }
        return pasted
    }

    fun undoLastInsert(): Boolean {
        val (lastText, _) = store.getUndoInsert()
        if (lastText.isEmpty()) return false
        val target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: lastFocusedNode ?: return false
        if (!target.isEditable || isBlockedAtInsertTime(target)) return false
        val current = target.text?.toString().orEmpty()
        val idx = current.lastIndexOf(lastText)
        if (idx < 0) return false
        val updated = current.removeRange(idx, idx + lastText.length)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, idx.coerceAtMost(updated.length))
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, idx.coerceAtMost(updated.length))
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            store.clearUndoInsert()
        }
        return ok
    }

    private fun notifyOverlay(show: Boolean, pkg: String, reason: String) {
        sendBroadcast(
            Intent(ACTION_FIELD_STATE).apply {
                setPackage(packageName)
                putExtra(EXTRA_SHOW_BUBBLE, show)
                putExtra(EXTRA_PACKAGE, pkg)
                putExtra(EXTRA_BLOCKED_REASON, reason)
            }
        )
    }

    private fun sendAbortBroadcast(pkg: String, reason: String) {
        sendBroadcast(
            Intent(ACTION_FOCUS_CHANGED_ABORT).apply {
                setPackage(packageName)
                putExtra(EXTRA_PACKAGE, pkg)
                putExtra(EXTRA_BLOCKED_REASON, reason)
            }
        )
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        detachOverlayView()
        if (instance === this) instance = null
    }
}
