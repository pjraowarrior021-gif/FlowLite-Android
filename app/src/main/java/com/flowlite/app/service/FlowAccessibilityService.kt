package com.flowlite.app.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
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
 * 1) Focused non-password input field detection + keyboard-visibility tracking.
 * 2) Banking/UPI app & password-field kill-switch (rechecked at INSERT time!).
 * 3) Mid-dictation focus/app change abort signal (discards audio immediately).
 * 4) Hosting the native floating bubble as TYPE_ACCESSIBILITY_OVERLAY (no SYSTEM_ALERT_WINDOW).
 * 5) Cursor-preserving ACTION_SET_TEXT with safe Clipboard + ACTION_PASTE fallback
 *    that restores the previous clipboard ONLY if the user did not change it in the meantime.
 * 6) Undo Last Insert support.
 */
class FlowAccessibilityService : AccessibilityService() {

    companion object {
        const val ACTION_FIELD_STATE = "com.flowlite.app.FIELD_STATE"
        const val ACTION_FOCUS_CHANGED_ABORT = "com.flowlite.app.FOCUS_CHANGED_ABORT"
        const val EXTRA_SHOW_BUBBLE = "extra_show_bubble"
        const val EXTRA_PACKAGE = "extra_package"
        const val EXTRA_BLOCKED_REASON = "extra_blocked_reason"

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
    private var lastFocusedNodeId: String = ""
    private var overlayWindowManager: WindowManager? = null
    private var attachedOverlayView: View? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = FlowStore(this)
        overlayWindowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        instance = this
    }

    /**
     * Attaches the native floating bubble using TYPE_ACCESSIBILITY_OVERLAY (no SYSTEM_ALERT_WINDOW).
     */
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
            lastFocusedNodeId = ""
            if (changed) sendAbortBroadcast(pkg, "banking_guard")
            notifyOverlay(show = false, pkg = pkg, reason = "banking_guard")
            return
        }

        val keyboardOpen = isSoftKeyboardVisible()
        val mode = settings.bubbleVisibilityMode

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val source = event.source ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (source != null && source.isEditable) {
                    if (isSensitiveInput(source)) {
                        lastFocusedNode = null
                        lastFocusedNodeId = ""
                        sendAbortBroadcast(pkg, "password_field")
                        notifyOverlay(show = false, pkg = pkg, reason = "password_field")
                    } else {
                        val nodeKey = "$pkg:${source.viewIdResourceName ?: source.hashCode()}"
                        if (lastFocusedNodeId.isNotEmpty() && lastFocusedNodeId != nodeKey) {
                            sendAbortBroadcast(pkg, "field_changed")
                        }
                        lastFocusedNode = source
                        lastFocusedNodeId = nodeKey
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
                val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val editableSafe = focused != null && focused.isEditable && !isSensitiveInput(focused)
                if (lastFocusedPackage.isNotEmpty() && pkg != lastFocusedPackage &&
                    event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                    !pkg.contains("inputmethod") && !pkg.contains("gboard") && !pkg.contains("honeyboard")
                ) {
                    sendAbortBroadcast(pkg, "app_changed")
                    lastFocusedPackage = pkg
                }
                if (editableSafe && focused != null) {
                    lastFocusedNode = focused
                }
                val shouldShow = when (mode) {
                    BubbleVisibilityMode.ALWAYS -> !isBanking
                    BubbleVisibilityMode.INPUT_FOCUSED -> editableSafe
                    BubbleVisibilityMode.KEYBOARD_OPEN -> editableSafe && keyboardOpen
                }
                notifyOverlay(
                    show = shouldShow,
                    pkg = pkg,
                    reason = if (focused != null && isSensitiveInput(focused)) "password_field" else ""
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
        if (node.isPassword) return true
        val type = node.inputType
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            ) return true
        }
        if (cls == InputType.TYPE_CLASS_NUMBER &&
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        ) {
            return true
        }
        return false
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
     * Inserts cleaned text at the cursor after rechecking password AND banking guards.
     * 1) Tries ACTION_SET_TEXT preserving existing text + cursor selection.
     * 2) Falls back to Clipboard + ACTION_PASTE and restores previous ClipData ONLY if
     *    the clipboard still contains our exact payload (never overwrites user's newer copy).
     */
    fun insertText(text: String): Boolean {
        if (text.isEmpty()) return false
        val target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: lastFocusedNode
        if (target == null || !target.isEditable || isBlockedAtInsertTime(target)) {
            return false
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
            return true
        }

        return pasteWithSafeClipboardRestore(target, insertPayload)
    }

    private fun pasteWithSafeClipboardRestore(target: AccessibilityNodeInfo, payload: String): Boolean {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val previousClip: ClipData? = runCatching { cm.primaryClip }.getOrNull()
        val label = "FlowLite-${System.nanoTime()}"
        cm.setPrimaryClip(ClipData.newPlainText(label, payload))
        val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (pasted) {
            store.saveUndoInsert(payload, lastFocusedPackage)
        }
        mainHandler.postDelayed({
            runCatching {
                val currentClip = cm.primaryClip
                val currentLabel = currentClip?.description?.label?.toString()
                val currentText = currentClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                // Only restore if the user did NOT copy something new during paste
                if (currentLabel == label && currentText == payload) {
                    if (previousClip != null) {
                        cm.setPrimaryClip(previousClip)
                    } else {
                        cm.clearPrimaryClip()
                    }
                }
            }
        }, 450L)
        return pasted
    }

    /**
     * Removes the most recently inserted dictation from the focused field after rechecking guards.
     */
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
