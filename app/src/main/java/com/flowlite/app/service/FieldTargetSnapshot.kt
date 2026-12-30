package com.flowlite.app.service

/**
 * Immutable snapshot of the dictation target field captured at start/stop and rechecked
 * immediately before text insertion.
 *
 * Includes a hashed `screenSignature` (derived from top-of-screen chat/window title nodes,
 * never storing raw chat content) so switching chats inside WhatsApp/Telegram that reuse the
 * exact same EditText view ID is detected and safely redirected to the clipboard.
 */
data class FieldTargetSnapshot(
    val packageName: String,
    val windowId: Int,
    val viewId: String,
    val screenSignature: Int
) {
    fun isValid(): Boolean = packageName.isNotBlank()

    fun matches(other: FieldTargetSnapshot?): Boolean {
        if (other == null) return false
        if (!isValid() || !other.isValid()) return false
        if (packageName != other.packageName) return false
        if (windowId != -1 && other.windowId != -1 && windowId != other.windowId) return false
        if (viewId.isNotEmpty() && other.viewId.isNotEmpty() && viewId != other.viewId) return false
        // Detect switching chats/conversations that share the same input view ID
        if (screenSignature != 0 && other.screenSignature != 0 && screenSignature != other.screenSignature) {
            return false
        }
        return true
    }

    companion object {
        /**
         * Produces a deterministic non-reversible hash for header/title text strings
         * (e.g. contact name, chat title, browser tab title) without persisting the text.
         */
        fun computeScreenSignature(headerCandidates: List<String>): Int {
            val normalized = headerCandidates
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(4)
                .joinToString("|")
            return if (normalized.isEmpty()) 0 else normalized.hashCode()
        }
    }
}
