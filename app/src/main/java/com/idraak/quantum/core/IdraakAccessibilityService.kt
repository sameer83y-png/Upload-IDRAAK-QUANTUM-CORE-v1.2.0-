package com.idraak.quantum.core

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.idraak.quantum.IdraakDiagnostics
import java.text.BreakIterator
import java.security.MessageDigest
import java.util.Locale

/**
 * User-enabled foreground UI bridge.
 * Only controls UI elements exposed by Android Accessibility in the foreground app.
 */
class IdraakAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        IdraakDiagnostics.recordEvent(applicationContext, "accessibility_service_connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // rootInActiveWindow is queried on demand so commands use the current screen.
    }

    override fun onInterrupt() {
        IdraakDiagnostics.recordEvent(applicationContext, "accessibility_service_interrupted")
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        IdraakDiagnostics.recordEvent(applicationContext, "accessibility_service_disconnected")
        super.onDestroy()
    }

    private fun normalized(value: CharSequence?): String =
        value?.toString()?.trim()?.lowercase(Locale.ROOT)
            ?.replace(Regex("\\s+"), " ")
            .orEmpty()

    // Every public accessibility operation runs inside one node scope. Nodes
    // returned by rootInActiveWindow/getChild/parent are recycled when that
    // operation finishes, including paths that return early.
    private val nodeScope = ThreadLocal<MutableList<AccessibilityNodeInfo>?>()

    private fun <T> withNodeScope(block: () -> T): T {
        val ownsScope = nodeScope.get() == null
        if (ownsScope) nodeScope.set(mutableListOf())
        try {
            return block()
        } finally {
            if (ownsScope) {
                val nodes = nodeScope.get().orEmpty()
                nodeScope.remove()
                val seen = java.util.IdentityHashMap<AccessibilityNodeInfo, Boolean>()
                nodes.forEach { node ->
                    if (seen.put(node, true) == null) {
                        try { node.recycle() } catch (_: Exception) { }
                    }
                }
            }
        }
    }

    private fun trackNode(node: AccessibilityNodeInfo?) {
        if (node != null) nodeScope.get()?.add(node)
    }

    private fun allNodes(root: AccessibilityNodeInfo, limit: Int = 600): List<AccessibilityNodeInfo> {
        val result = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        trackNode(root)
        queue.add(root)
        while (queue.isNotEmpty() && result.size < limit) {
            val node = queue.removeFirst()
            result.add(node)
            for (index in 0 until node.childCount) {
                // Bound queued as well as processed nodes; otherwise a wide
                // accessibility tree could allocate far beyond the 600-node cap.
                if (result.size + queue.size >= limit) break
                val child = node.getChild(index)
                if (child != null) {
                    trackNode(child)
                    queue.addLast(child)
                }
            }
        }
        return result
    }

    private fun uniqueMatchingNode(
        root: AccessibilityNodeInfo,
        query: String
    ): AccessibilityNodeInfo? {
        val visibleNodes = allNodes(root).filter { it.isVisibleToUser }
        val labels = visibleNodes.map { node ->
            listOfNotNull(
                node.text?.toString(),
                node.contentDescription?.toString(),
                node.hintText?.toString()
            )
        }
        val index = AccessibilityMatchPolicy.findUniqueMatchIndex(labels, query) ?: return null
        return visibleNodes.getOrNull(index)
    }

    private fun performClick(node: AccessibilityNodeInfo): Boolean {
        var candidate: AccessibilityNodeInfo? = node
        var depth = 0
        while (candidate != null && depth < 10) {
            if (candidate.isEnabled && candidate.isClickable &&
                candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            ) return true
            val parent = candidate.parent
            trackNode(parent)
            candidate = parent
            depth++
        }
        return false
    }

    private fun dispatchTap(bounds: Rect, durationMs: Long = 90L): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || bounds.isEmpty) return false
        val centerX = bounds.centerX().toFloat()
        val centerY = bounds.centerY().toFloat()
        // GestureDescription needs a path with non-zero length; moveTo() alone
        // creates a zero-length path and can make fallback taps/long-presses fail.
        val path = Path().apply {
            moveTo(centerX, centerY)
            lineTo(centerX + 1f, centerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun clickVisibleText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // Never guess when several visible controls have the same or similar label.
        val node = uniqueMatchingNode(root, query) ?: return false
        if (performClick(node)) return true
        // Some apps expose a label but omit the clickable parent from the node tree.
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return node.isEnabled && bounds.width() > 0 && bounds.height() > 0 &&
            bounds.width() < resources.displayMetrics.widthPixels * 0.95f &&
            bounds.height() < resources.displayMetrics.heightPixels * 0.45f &&
            dispatchTap(bounds)
    }

    /** Stable, bounded fingerprint of the currently exposed foreground UI. */
    private fun screenSnapshotToken(root: AccessibilityNodeInfo): String {
        val snapshot = StringBuilder(16_384)
            .append(root.packageName?.toString().orEmpty())
            .append('|')
            .append(root.windowId)
        allNodes(root).forEach { node ->
            if (!node.isVisibleToUser) return@forEach
            val labels = listOfNotNull(
                node.text?.toString(),
                node.contentDescription?.toString(),
                node.hintText?.toString()
            ).map { it.trim().take(160) }.filter { it.isNotBlank() }
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            snapshot.append('\n')
                .append(node.className?.toString().orEmpty().take(120))
                .append('|')
                .append(node.viewIdResourceName.orEmpty().take(160))
                .append('|')
                .append(bounds.left).append(',').append(bounds.top).append(',')
                .append(bounds.right).append(',').append(bounds.bottom)
                .append('|')
                .append(if (node.isEnabled) '1' else '0')
                .append(if (node.isClickable) '1' else '0')
                .append('|')
                .append(labels.joinToString(separator = "~"))
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(snapshot.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun currentScreenSnapshotToken(): String? {
        val root = rootInActiveWindow ?: return null
        return screenSnapshotToken(root)
    }

    /**
     * Confirms a sensitive click only if the foreground UI still matches the snapshot
     * that was visible when the user was asked. Fingerprint and click share one node scope.
     */
    private fun clickVisibleTextIfUnchanged(query: String, expectedToken: String): Boolean {
        val root = rootInActiveWindow ?: return false
        if (expectedToken.isBlank() || screenSnapshotToken(root) != expectedToken) return false
        val node = uniqueMatchingNode(root, query) ?: return false
        if (performClick(node)) return true
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return node.isEnabled && bounds.width() > 0 && bounds.height() > 0 &&
            bounds.width() < resources.displayMetrics.widthPixels * 0.95f &&
            bounds.height() < resources.displayMetrics.heightPixels * 0.45f &&
            dispatchTap(bounds)
    }

    private fun doubleTapVisibleText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // Only double-tap a unique visible label; never guess between duplicate controls.
        val node = uniqueMatchingNode(root, query) ?: return false
        if (!node.isEnabled) return false
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.isEmpty ||
            bounds.width() >= resources.displayMetrics.widthPixels * 0.95f ||
            bounds.height() >= resources.displayMetrics.heightPixels * 0.45f ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.N
        ) return false

        val centerX = bounds.centerX().toFloat()
        val centerY = bounds.centerY().toFloat()
        fun tapPath() = Path().apply {
            moveTo(centerX, centerY)
            lineTo(centerX + 1f, centerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(tapPath(), 0, 70))
            .addStroke(GestureDescription.StrokeDescription(tapPath(), 160, 70))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun longPressVisibleText(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        // Ambiguous labels are rejected rather than long-pressing an arbitrary control.
        val node = uniqueMatchingNode(root, query) ?: return false
        var candidate: AccessibilityNodeInfo? = node
        var depth = 0
        while (candidate != null && depth < 10) {
            if (candidate.isEnabled &&
                candidate.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            ) return true
            val parent = candidate.parent
            trackNode(parent)
            candidate = parent
            depth++
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        return node.isEnabled && bounds.width() > 0 && bounds.height() > 0 &&
            bounds.width() < resources.displayMetrics.widthPixels * 0.95f &&
            bounds.height() < resources.displayMetrics.heightPixels * 0.45f &&
            dispatchTap(bounds, 900L)
    }

    private fun scroll(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        trackNode(root)
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (root.performAction(action)) return true
        for (node in allNodes(root)) {
            if (node.isVisibleToUser && node.isEnabled && node.isScrollable &&
                node.performAction(action)
            ) return true
        }
        return false
    }

    private fun scrollRepeatedly(forward: Boolean, count: Int): Int {
        var completed = 0
        repeat(count.coerceIn(1, 5)) {
            val moved = scroll(forward) || swipeScreen(forward)
            if (!moved) return completed
            completed++
        }
        return completed
    }

    /** Returns bounded screen coordinates for visible, unlabeled image controls only. */
    private fun readVisibleUnlabeledIconBounds(): List<Rect> {
        val root = rootInActiveWindow ?: return emptyList()
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val minSize = (24f * density).toInt()
        val maxSize = (180f * density).toInt()
        val candidates = allNodes(root).mapNotNull { node ->
            if (!node.isVisibleToUser || node.isPassword || !node.isClickable) return@mapNotNull null
            val className = node.className?.toString().orEmpty()
            if (!className.contains("ImageView", true) &&
                !className.contains("ImageButton", true)
            ) return@mapNotNull null

            val hasLabel = listOf(node.text, node.contentDescription, node.hintText)
                .any { !it.isNullOrBlank() }
            if (hasLabel) return@mapNotNull null

            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() !in minSize..maxSize ||
                bounds.height() !in minSize..maxSize
            ) return@mapNotNull null
            val ratio = bounds.width().toFloat() / bounds.height().toFloat()
            if (ratio !in 0.65f..1.55f) return@mapNotNull null
            bounds
        }.sortedBy { it.width().toLong() * it.height().toLong() }

        val unique = ArrayList<Rect>()
        for (candidate in candidates) {
            val duplicate = unique.any { existing ->
                val overlap = Rect(existing)
                if (!overlap.intersect(candidate)) {
                    false
                } else {
                    val overlapArea = overlap.width().toLong() * overlap.height().toLong()
                    val smallerArea = minOf(
                        existing.width().toLong() * existing.height().toLong(),
                        candidate.width().toLong() * candidate.height().toLong()
                    )
                    smallerArea > 0L && overlapArea.toDouble() / smallerArea.toDouble() >= 0.75
                }
            }
            if (!duplicate) unique.add(Rect(candidate))
            if (unique.size >= 8) break
        }
        return unique
    }

    /**
     * Summarizes only roles and labels explicitly exposed by Android Accessibility.
     * It does not guess the meaning of unlabeled image-only icons.
     */
    private fun readVisibleUiSummary(): String {
        val root = rootInActiveWindow ?: return ""
        val output = LinkedHashSet<String>()
        for (node in allNodes(root)) {
            if (!AccessibilityMatchPolicy.isSafeReadableNode(
                    node.isVisibleToUser, node.isPassword
                )
            ) continue
            val rawLabel = listOfNotNull(
                node.text?.toString(), node.contentDescription?.toString(), node.hintText?.toString()
            ).map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(" / ")
            val label = NotificationPrivacyPolicy.sanitize(rawLabel)?.take(180).orEmpty()
            if (label.isBlank()) continue
            val className = node.className?.toString().orEmpty()
            val role = when {
                className.contains("ImageButton", true) -> "image button"
                className.contains("CheckBox", true) -> "checkbox"
                className.contains("Switch", true) -> "switch"
                className.contains("EditText", true) -> "text field"
                className.contains("Button", true) || node.isClickable -> "interactive control"
                className.contains("ImageView", true) -> "image"
                else -> "text/element"
            }
            output.add("$role: $label")
            if (output.size >= 40 || output.sumOf { it.length } >= 2600) break
        }
        return output.joinToString("\n").take(2600)
    }

    private fun readVisibleText(): String {
        val root = rootInActiveWindow ?: return ""
        val output = LinkedHashSet<String>()
        for (node in allNodes(root)) {
            if (!AccessibilityMatchPolicy.isSafeReadableNode(
                    node.isVisibleToUser, node.isPassword
                )
            ) continue
            listOf(node.text, node.contentDescription, node.hintText).forEach { value ->
                val rawLabel = value?.toString()?.trim().orEmpty()
                // Do not read aloud or copy credential/financial notification-like
                // content from foreground UI, even when the node is not a password field.
                val label = NotificationPrivacyPolicy.sanitize(rawLabel)
                if (!label.isNullOrBlank()) output.add(label)
            }
            if (output.sumOf { it.length } >= 4000) break
        }
        return output.joinToString("\n").take(4000)
    }


    private fun setTextInField(fieldLabel: String, value: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val node = uniqueMatchingNode(root, fieldLabel) ?: return false
        if (!AccessibilityMatchPolicy.isSafeEditableTarget(
                node.isVisibleToUser, node.isEnabled, node.isEditable, node.isPassword
            )
        ) return false
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                value
            )
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun searchVisibleApp(query: String): Boolean {
        val root = rootInActiveWindow ?: return false
        val editableFields = allNodes(root).filter { node ->
            AccessibilityMatchPolicy.isSafeEditableTarget(
                node.isVisibleToUser, node.isEnabled, node.isEditable, node.isPassword
            )
        }
        val searchTerms = listOf("search", "find", "تلاش", "کھوج", "buscar")
        val searchFields = editableFields.filter { node ->
            val label = normalized(node.hintText).ifBlank {
                normalized(node.contentDescription).ifBlank { normalized(node.text) }
            }
            searchTerms.any { label.contains(it) }
        }
        val target = when {
            searchFields.size == 1 -> searchFields.single()
            searchFields.size > 1 -> return false
            editableFields.count { it.isFocused } == 1 -> editableFields.single { it.isFocused }
            else -> return false
        }
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                query
            )
        }
        if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) return false

        val submitTerms = searchTerms + listOf("go", "submit", "done", "ابحث", "چلو")
        val searchButtons = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isClickable &&
                !node.isEditable && submitTerms.any { term ->
                    normalized(node.text) == term ||
                        normalized(node.contentDescription) == term ||
                        normalized(node.text).contains(term) ||
                        normalized(node.contentDescription).contains(term)
                }
        }
        if (searchButtons.size == 1 && performClick(searchButtons.single())) return true

        // Some apps submit immediately after ACTION_SET_TEXT; otherwise
        // leave the query in the field without guessing at an unrelated control.
        return true
    }

    private fun controlMedia(action: String): Boolean {
        val labels = when (action) {
            "play" -> listOf("play", "play video", "resume", "پلے", "چلائیں", "چلاؤ", "ویڈیو چلاؤ", "ویڈیو چلائیں")
            "pause" -> listOf("pause", "pause video", "پاز", "روکیں", "روکو", "ویڈیو روکیں", "ویڈیو روک دو")
            "next" -> listOf("next", "next video", "skip", "اگلا", "اگلی", "اگلی ویڈیو", "اگلا ویڈیو")
            "previous" -> listOf("previous", "previous video", "پچھلا", "پچھلی", "پچھلی ویڈیو", "پچھلا ویڈیو")
            else -> emptyList()
        }
        return labels.any { label -> clickVisibleText(label) }
    }

    private fun seekBySeconds(offsetSeconds: Long): Boolean {
        val root = rootInActiveWindow ?: return false
        val seekBars = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled &&
                (node.rangeInfo != null ||
                    node.className?.toString()?.contains("SeekBar", ignoreCase = true) == true)
        }
        if (seekBars.size != 1) return false
        val node = seekBars.single()
        val range = node.rangeInfo ?: return false
        // Media timelines commonly expose milliseconds. Do not guess when the
        // range is a percentage or an unknown scale.
        if (range.type != AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT ||
            range.max < 1000f || range.max <= range.min
        ) return false
        val target = (range.current + offsetSeconds * 1000f)
            .coerceIn(range.min, range.max)
        val arguments = Bundle().apply {
            putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target)
        }
        return node.performAction(
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
            arguments
        )
    }

    private fun global(action: Int): Boolean = performGlobalAction(action)

    private fun showRecentApps(): Boolean = global(GLOBAL_ACTION_RECENTS)

    private fun takeSystemScreenshot(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return global(GLOBAL_ACTION_TAKE_SCREENSHOT)
    }

    private fun copyVisibleScreenText(): Boolean {
        val text = readVisibleText().trim()
        if (text.isBlank()) return false
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("Idraak screen text", text))
        return true
    }

    /**
     * Pastes clipboard content only into the single currently focused, editable,
     * non-password field. It never reads or speaks clipboard contents.
     */
    /**
     * Clears only the single focused, visible, editable, non-password text field.
     * It never guesses which field to change and never targets password inputs.
     */
    /**
     * Uses an explicitly visible Undo/Redo control supplied by the foreground app.
     * Android Accessibility does not define generic ACTION_UNDO/ACTION_REDO actions
     * for editable nodes, so Idraak must never pretend those actions exist.
     * A unique visible menu/button label is required; ambiguous matches are rejected.
     */
    private fun performFocusedTextHistoryAction(redo: Boolean): Boolean {
        val labels = if (redo) {
            listOf("Redo", "Redo typing", "Redo change", "دوبارہ کریں", "دوبارہ لاگو کریں", "دوبارہ کرو", "फिर से करें", "दोहराएं")
        } else {
            listOf("Undo", "Undo typing", "Undo change", "واپس کریں", "واپس کرو", "تبدیلی واپس کریں", "पूर्ववत करें", "वापस करें")
        }
        return labels.any { label -> clickVisibleText(label) }
    }

    /**
     * Selects all text only in one focused, visible, editable, non-password field.
     */
    private fun selectAllFocusedText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val textLength = field.text?.length ?: return false
        if (textLength == 0) return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, textLength)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Copies only an explicitly selected range in the focused non-password field. */
    private fun copySelectedFocusedText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val selectionStart = field.textSelectionStart
        val selectionEnd = field.textSelectionEnd
        if (selectionStart < 0 || selectionEnd <= selectionStart) return false
        return field.performAction(AccessibilityNodeInfo.ACTION_COPY)
    }

    /** Cuts only an explicitly selected range in the focused non-password field. */
    private fun cutSelectedFocusedText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val selectionStart = field.textSelectionStart
        val selectionEnd = field.textSelectionEnd
        if (selectionStart < 0 || selectionEnd <= selectionStart) return false
        return field.performAction(AccessibilityNodeInfo.ACTION_CUT)
    }


    /** Selects one uniquely matching phrase in the single focused, visible, editable, non-password field. */
    private fun selectExactFocusedText(phrase: String): Boolean {
        if (phrase.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val start = text.indexOf(phrase, ignoreCase = true)
        if (start < 0) return false
        val second = text.indexOf(phrase, startIndex = start + phrase.length, ignoreCase = true)
        if (second >= 0) return false
        val end = start + phrase.length
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the innermost matching bracket span containing the cursor in a safe field. */
    private fun selectBracketedTextAtCursor(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val closingFor = mapOf('(' to ')', '[' to ']', '{' to '}')
        val openingFor = closingFor.entries.associate { it.value to it.key }
        val stack = ArrayDeque<Pair<Char, Int>>()
        val candidates = mutableListOf<Pair<Int, Int>>()
        text.forEachIndexed { index, char ->
            if (char in closingFor.keys) {
                stack.addLast(char to index)
            } else {
                val expectedOpening = openingFor[char]
                if (expectedOpening != null && stack.lastOrNull()?.first == expectedOpening) {
                    val (opening, start) = stack.removeLast()
                    if (cursor >= start + 1 && cursor <= index && index > start + 1) {
                        candidates.add(start to index)
                    }
                }
            }
        }

        val containing = candidates.filter { (start, end) ->
            cursor >= start + 1 && cursor <= end
        }
        if (containing.isEmpty()) return false
        val smallestLength = containing.minOf { it.second - it.first }
        val smallest = containing.filter { it.second - it.first == smallestLength }
        if (smallest.size != 1) return false
        val (openingIndex, closingIndex) = smallest.single()
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, openingIndex + 1)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, closingIndex)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the uniquely quoted span containing the cursor in a safe focused field. */
    private fun selectQuotedTextAtCursor(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val quotePairs = listOf(
            '"' to '"', '“' to '”', '‘' to '’', '„' to '”',
            '«' to '»', '「' to '」', '『' to '』'
        )
        val matches = mutableListOf<IntRange>()
        for ((opening, closing) in quotePairs) {
            var searchFrom = 0
            while (searchFrom < text.length) {
                val start = text.indexOf(opening, searchFrom)
                if (start < 0) break
                val end = text.indexOf(closing, start + 1)
                if (end < 0) break
                if (cursor >= start + 1 && cursor <= end) {
                    matches.add((start + 1)..(end - 1))
                }
                searchFrom = end + 1
            }
        }
        if (matches.size != 1) return false
        val range = matches.single()
        if (range.isEmpty() || range.first < 0 || range.last >= text.length) return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, range.first)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, range.last + 1)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the sentence containing the cursor in one safe focused text field. */
    private fun selectCurrentSentence(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(text)
        var start = iterator.first()
        while (true) {
            val end = iterator.next()
            if (end == BreakIterator.DONE) break
            if (cursor >= start && cursor < end ||
                cursor == text.length && end == text.length
            ) {
                var selectionStart = start
                var selectionEnd = end
                while (selectionStart < selectionEnd && text[selectionStart].isWhitespace()) {
                    selectionStart++
                }
                while (selectionEnd > selectionStart && text[selectionEnd - 1].isWhitespace()) {
                    selectionEnd--
                }
                if (selectionEnd <= selectionStart || cursor < selectionStart ||
                    cursor > selectionEnd
                ) return false
                val arguments = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selectionStart)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selectionEnd)
                }
                return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
            }
            start = end
        }
        return false
    }

    /** Selects the paragraph containing the cursor in one safe focused text field. */
    private fun selectCurrentParagraph(): Boolean =
        selectParagraphAtCursor(forward = null)

    /** Selects the containing paragraph or nearest paragraph in the requested direction. */
    private fun selectAdjacentParagraph(forward: Boolean): Boolean =
        selectParagraphAtCursor(forward)

    /**
     * Blank lines (including CRLF and whitespace-only lines) separate paragraphs.
     * The selected range excludes separators and surrounding whitespace.
     */
    private fun selectParagraphAtCursor(forward: Boolean?): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val separators = Regex("(?:\\r?\\n)[\\t ]*(?:\\r?\\n)+").findAll(text).toList()
        val ranges = ArrayList<Pair<Int, Int>>()
        var segmentStart = 0
        for (separator in separators) {
            var start = segmentStart
            var end = separator.range.first
            while (start < end && text[start].isWhitespace()) start++
            while (end > start && text[end - 1].isWhitespace()) end--
            if (end > start) ranges.add(start to end)
            segmentStart = separator.range.last + 1
        }
        var start = segmentStart
        var end = text.length
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (end > start) ranges.add(start to end)
        if (ranges.isEmpty()) return false

        val selected = ranges.firstOrNull { (a, b) -> cursor >= a && cursor <= b }
            ?: when (forward) {
                true -> ranges.firstOrNull { (a, _) -> a >= cursor }
                false -> ranges.lastOrNull { (_, b) -> b <= cursor }
                null -> null
            } ?: return false

        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selected.first)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selected.second)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects only the current logical line in one focused, visible, editable, non-password field. */
    private fun selectCurrentLine(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val lineStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
            .let { if (cursor == 0 || it < 0) 0 else it + 1 }
        val nextBreak = text.indexOf('\n', cursor)
        val lineEnd = if (nextBreak < 0) text.length else nextBreak
        if (lineEnd <= lineStart) return false

        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, lineStart)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, lineEnd)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the adjacent non-empty line at a collapsed cursor in a safe text field. */
    private fun selectAdjacentLine(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val ranges = Regex("[^\\r\\n]+").findAll(text).mapNotNull { match ->
            var start = match.range.first
            var end = match.range.last + 1
            while (start < end && text[start].isWhitespace()) start++
            while (end > start && text[end - 1].isWhitespace()) end--
            if (end > start) start to end else null
        }.toList()
        if (ranges.isEmpty()) return false

        val selected = ranges.firstOrNull { (start, end) ->
            cursor > start && cursor < end
        } ?: if (forward) {
            ranges.firstOrNull { (start, _) -> start >= cursor }
        } else {
            ranges.lastOrNull { (_, end) -> end <= cursor }
        } ?: return false

        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selected.first)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selected.second)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the word at the cursor in one focused, visible, editable, non-password field. */
    private fun selectWordAtCursor(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        if (text.isEmpty()) return false

        val selectionStart = field.textSelectionStart
        val selectionEnd = field.textSelectionEnd
        if (selectionStart < 0 || selectionEnd != selectionStart || selectionStart > text.length) {
            return false
        }

        fun isWordChar(char: Char): Boolean {
            val type = Character.getType(char)
            return char.isLetterOrDigit() || char == '_' ||
                type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
        }

        val probe = when {
            selectionStart < text.length && isWordChar(text[selectionStart]) -> selectionStart
            selectionStart > 0 && isWordChar(text[selectionStart - 1]) -> selectionStart - 1
            else -> return false
        }
        var start = probe
        var end = probe + 1
        while (start > 0 && isWordChar(text[start - 1])) start--
        while (end < text.length && isWordChar(text[end])) end++
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves a collapsed cursor to the start of the adjacent paragraph in one safe field. */
    private fun moveFocusedCursorByParagraph(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val separators = Regex("(?:\\r?\\n)[\\t ]*(?:\\r?\\n)+").findAll(text).toList()
        val starts = ArrayList<Int>()
        var segmentStart = 0
        for (separator in separators) {
            var start = segmentStart
            val end = separator.range.first
            while (start < end && text[start].isWhitespace()) start++
            if (start < end) starts.add(start)
            segmentStart = separator.range.last + 1
        }
        var finalStart = segmentStart
        while (finalStart < text.length && text[finalStart].isWhitespace()) finalStart++
        if (finalStart < text.length) starts.add(finalStart)
        if (starts.isEmpty()) return false

        val destination = if (forward) {
            starts.firstOrNull { it > cursor }
        } else {
            starts.lastOrNull { it < cursor }
        } ?: return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, destination)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, destination)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves a collapsed cursor to the start of the adjacent sentence in a safe field. */
    private fun moveFocusedCursorBySentence(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(text)
        val starts = ArrayList<Int>()
        var start = iterator.first()
        while (true) {
            val end = iterator.next()
            if (end == BreakIterator.DONE) break
            var cleanStart = start
            while (cleanStart < end && text[cleanStart].isWhitespace()) cleanStart++
            if (cleanStart < end) starts.add(cleanStart)
            start = end
        }
        if (starts.isEmpty()) return false

        val destination = if (forward) {
            starts.firstOrNull { it > cursor }
        } else {
            starts.lastOrNull { it < cursor }
                ?: starts.firstOrNull { it == cursor }
        } ?: return false
        if (destination == cursor) return false

        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, destination)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, destination)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves the collapsed cursor to the start or end of its current logical line. */
    private fun moveFocusedCursorToLineEdge(toEnd: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (cursor < 0 || field.textSelectionEnd != cursor || cursor > text.length) return false

        val start = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
            .let { if (cursor == 0 || it < 0) 0 else it + 1 }
        var end = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
        if (end > start && text[end - 1] == '\r') end--
        val destination = if (toEnd) end else start
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, destination)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, destination)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves a collapsed cursor vertically by one logical text line, preserving its column. */
    private fun moveFocusedCursorByLine(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (cursor < 0 || field.textSelectionEnd != cursor || cursor > text.length) return false

        val currentStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0))
            .let { if (cursor == 0 || it < 0) 0 else it + 1 }
        val currentEnd = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
        val column = (cursor - currentStart).coerceAtLeast(0)
        val targetStart: Int
        val targetEnd: Int
        if (forward) {
            if (currentEnd >= text.length) return false
            targetStart = currentEnd + 1
            targetEnd = text.indexOf('\n', targetStart).let { if (it < 0) text.length else it }
        } else {
            if (currentStart == 0) return false
            targetEnd = currentStart - 1
            targetStart = text.lastIndexOf('\n', (targetEnd - 1).coerceAtLeast(0))
                .let { if (it < 0) 0 else it + 1 }
        }
        val destination = (targetStart + column).coerceAtMost(targetEnd)
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, destination)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, destination)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves one Unicode code point from a collapsed cursor in a safe editable field. */
    private fun moveFocusedCursorByCharacter(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val start = field.textSelectionStart
        val end = field.textSelectionEnd
        if (start < 0 || end != start || start > text.length) return false
        if (forward && start == text.length || !forward && start == 0) return false

        val next = Character.offsetByCodePoints(text, start, if (forward) 1 else -1)
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, next)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, next)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Moves the collapsed cursor to the previous/next word boundary in one safe field. */
    private fun moveFocusedCursorByWord(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getWordInstance(Locale.ROOT)
        iterator.setText(text)
        fun isWordSegment(start: Int, end: Int): Boolean {
            var index = start
            while (index < end) {
                val codePoint = text.codePointAt(index)
                val type = Character.getType(codePoint)
                if (Character.isLetterOrDigit(codePoint) || codePoint == '_'.code ||
                    type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt()
                ) return true
                index += Character.charCount(codePoint)
            }
            return false
        }

        var destination = BreakIterator.DONE
        if (forward) {
            var start = cursor
            var end = iterator.following(start)
            while (end != BreakIterator.DONE) {
                if (isWordSegment(start, end)) {
                    destination = end
                    break
                }
                start = end
                end = iterator.following(start)
            }
        } else {
            var end = cursor
            var start = iterator.preceding(end)
            while (start != BreakIterator.DONE) {
                if (isWordSegment(start, end)) {
                    destination = start
                    break
                }
                end = start
                start = iterator.preceding(end)
            }
        }
        if (destination == BreakIterator.DONE || destination == cursor) return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, destination)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, destination)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the sentence before/after the cursor, or the containing sentence, safely. */
    private fun selectAdjacentSentence(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getSentenceInstance(Locale.ROOT)
        iterator.setText(text)
        val candidates = ArrayList<Pair<Int, Int>>()
        var start = iterator.first()
        while (true) {
            val end = iterator.next()
            if (end == BreakIterator.DONE) break
            var cleanStart = start
            var cleanEnd = end
            while (cleanStart < cleanEnd && text[cleanStart].isWhitespace()) cleanStart++
            while (cleanEnd > cleanStart && text[cleanEnd - 1].isWhitespace()) cleanEnd--
            if (cleanEnd > cleanStart) candidates.add(cleanStart to cleanEnd)
            start = end
        }

        val selected = candidates.firstOrNull { (a, b) ->
            cursor > a && cursor < b
        } ?: if (forward) {
            candidates.firstOrNull { (a, _) -> a >= cursor }
        } else {
            candidates.lastOrNull { (_, b) -> b <= cursor }
        } ?: return false

        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selected.first)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selected.second)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects the nearest previous or next word at a collapsed cursor in one safe field. */
    private fun selectAdjacentWord(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getWordInstance(Locale.ROOT)
        iterator.setText(text)
        fun containsWord(start: Int, end: Int): Boolean {
            var index = start
            while (index < end) {
                val codePoint = text.codePointAt(index)
                val type = Character.getType(codePoint)
                if (Character.isLetterOrDigit(codePoint) || codePoint == '_'.code ||
                    type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt()
                ) return true
                index += Character.charCount(codePoint)
            }
            return false
        }

        var selectionStart = BreakIterator.DONE
        var selectionEnd = BreakIterator.DONE
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            if (containsWord(start, end)) {
                when {
                    // If the cursor is inside a word, select that complete word.
                    cursor > start && cursor < end -> {
                        selectionStart = start
                        selectionEnd = end
                        break
                    }
                    forward && start >= cursor -> {
                        selectionStart = start
                        selectionEnd = end
                        break
                    }
                    !forward && end <= cursor -> {
                        // Keep scanning so the closest preceding word wins.
                        selectionStart = start
                        selectionEnd = end
                    }
                }
            }
            start = end
            end = iterator.next()
        }

        if (selectionStart == BreakIterator.DONE || selectionEnd <= selectionStart) return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, selectionStart)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selectionEnd)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Deletes the previous/next word portion at a collapsed cursor in one safe field. */
    private fun deleteFocusedWord(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (text.isEmpty() || cursor < 0 || field.textSelectionEnd != cursor ||
            cursor > text.length
        ) return false

        val iterator = BreakIterator.getWordInstance(Locale.ROOT)
        iterator.setText(text)
        fun isWordSegment(start: Int, end: Int): Boolean {
            var index = start
            while (index < end) {
                val codePoint = text.codePointAt(index)
                val type = Character.getType(codePoint)
                if (Character.isLetterOrDigit(codePoint) || codePoint == '_'.code ||
                    type == Character.NON_SPACING_MARK.toInt() ||
                    type == Character.COMBINING_SPACING_MARK.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt()
                ) return true
                index += Character.charCount(codePoint)
            }
            return false
        }

        var deleteStart = -1
        var deleteEnd = -1
        if (forward) {
            var start = iterator.isBoundary(cursor).let {
                if (it) cursor else iterator.preceding(cursor)
            }
            if (start == BreakIterator.DONE) start = 0
            var end = iterator.following(start)
            while (end != BreakIterator.DONE) {
                if (end > cursor && isWordSegment(start, end)) {
                    deleteStart = maxOf(start, cursor)
                    deleteEnd = end
                    break
                }
                start = end
                end = iterator.following(start)
            }
        } else {
            var end = if (iterator.isBoundary(cursor)) cursor else iterator.following(cursor)
            if (end == BreakIterator.DONE) end = text.length
            var start = iterator.preceding(end)
            while (start != BreakIterator.DONE) {
                if (start < cursor && isWordSegment(start, end)) {
                    deleteStart = start
                    deleteEnd = minOf(end, cursor)
                    break
                }
                end = start
                start = iterator.preceding(end)
            }
        }
        if (deleteStart < 0 || deleteEnd <= deleteStart) return false
        val updatedText = text.removeRange(deleteStart, deleteEnd)
        val setTextArguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updatedText)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArguments)) return false
        val selectionArguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, deleteStart)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, deleteStart)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArguments)
        return true
    }

    /** Replaces only an explicit selection in one visible, focused, non-password field. */
    private fun replaceSelectedFocusedText(replacement: String): Boolean {
        if (replacement.isEmpty()) return false
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val start = field.textSelectionStart
        val end = field.textSelectionEnd
        if (start < 0 || end <= start || end > text.length) return false

        val updatedText = text.replaceRange(start, end, replacement)
        val setTextArguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                updatedText
            )
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArguments)) return false

        val newCursor = start + replacement.length
        val selectionArguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursor)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArguments)
        return true
    }

    /** Deletes one Unicode code point beside a collapsed cursor; never deletes a selection. */
    private fun deleteFocusedCharacter(forward: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val text = field.text?.toString() ?: return false
        val cursor = field.textSelectionStart
        if (cursor < 0 || field.textSelectionEnd != cursor || cursor > text.length) return false
        if (forward && cursor == text.length || !forward && cursor == 0) return false
        val deleteStart = if (forward) cursor else Character.offsetByCodePoints(text, cursor, -1)
        val deleteEnd = if (forward) Character.offsetByCodePoints(text, cursor, 1) else cursor
        val updatedText = text.removeRange(deleteStart, deleteEnd)
        val setTextArguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updatedText)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setTextArguments)) return false
        val selectionArguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, deleteStart)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, deleteStart)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectionArguments)
        return true
    }

    private fun moveFocusedCursor(toEnd: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val textLength = field.text?.length ?: return false
        val position = if (toEnd) textLength else 0
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, position)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, position)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    /** Selects from the collapsed cursor to one edge; existing selections are left untouched. */
    private fun selectFromCursorToEdge(toEnd: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        val textLength = field.text?.length ?: return false
        val start = field.textSelectionStart
        val end = field.textSelectionEnd
        if (textLength == 0 || start < 0 || end != start || start > textLength) return false
        val edge = if (toEnd) textLength else 0
        if (edge == start) return false
        val arguments = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, minOf(start, edge))
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, maxOf(start, edge))
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, arguments)
    }

    private fun clearFocusedTextField(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val field = focusedFields.single()
        if (field.text.isNullOrEmpty()) return false
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                ""
            )
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun pasteClipboardText(): Boolean {
        val root = rootInActiveWindow ?: return false
        val focusedFields = allNodes(root).filter { node ->
            node.isVisibleToUser && node.isEnabled && node.isEditable &&
                node.isFocused && !node.isPassword
        }
        if (focusedFields.size != 1) return false
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        if (!clipboard.hasPrimaryClip()) return false
        val description = clipboard.primaryClipDescription ?: return false
        if (!description.hasMimeType("text/*")) return false
        return focusedFields.single().performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun swipeScreen(up: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels / 2f
        val startY = if (up) metrics.heightPixels * 0.78f else metrics.heightPixels * 0.24f
        val endY = if (up) metrics.heightPixels * 0.24f else metrics.heightPixels * 0.78f
        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun swipeHorizontal(left: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val metrics = resources.displayMetrics
        val centerY = metrics.heightPixels * 0.5f
        val startX = if (left) metrics.widthPixels * 0.82f else metrics.widthPixels * 0.18f
        val endX = if (left) metrics.widthPixels * 0.18f else metrics.widthPixels * 0.82f
        val path = Path().apply {
            moveTo(startX, centerY)
            lineTo(endX, centerY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return dispatchGesture(gesture, null, null)
    }


    /**
     * Performs an explicit two-finger pinch around the screen center.
     */
    private fun pinchZoom(zoomIn: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val metrics = resources.displayMetrics
        val centerX = metrics.widthPixels / 2f
        val centerY = metrics.heightPixels / 2f
        val innerX = metrics.widthPixels * 0.035f
        val outerX = metrics.widthPixels * 0.16f
        val innerY = metrics.heightPixels * 0.0175f
        val outerY = metrics.heightPixels * 0.08f
        val startX = if (zoomIn) innerX else outerX
        val endX = if (zoomIn) outerX else innerX
        val startY = if (zoomIn) innerY else outerY
        val endY = if (zoomIn) outerY else innerY
        val firstPath = Path().apply {
            moveTo(centerX - startX, centerY - startY)
            lineTo(centerX - endX, centerY - endY)
        }
        val secondPath = Path().apply {
            moveTo(centerX + startX, centerY + startY)
            lineTo(centerX + endX, centerY + endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(firstPath, 0, 450))
            .addStroke(GestureDescription.StrokeDescription(secondPath, 0, 450))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile private var activeService: IdraakAccessibilityService? = null

        /**
         * Records unexpected Accessibility API failures while keeping the command
         * flow alive. A normal false/null result (for example, no matching UI node)
         * is not treated as an error.
         */
        private inline fun <T> guarded(
            component: String,
            fallback: T,
            action: (IdraakAccessibilityService) -> T
        ): T {
            val service = activeService ?: return fallback
            return try {
                service.withNodeScope { action(service) }
            } catch (error: Exception) {
                try {
                    IdraakDiagnostics.recordNonFatal(
                        service.applicationContext,
                        component,
                        error
                    )
                } catch (_: Exception) {
                    // Diagnostics must never crash the Accessibility command path.
                }
                fallback
            }
        }

        fun isConnected(): Boolean = activeService != null
        fun currentScreenToken(): String? =
            guarded("accessibility.confirmation_snapshot", null as String?) {
                it.currentScreenSnapshotToken()
            }
        fun clickTextIfScreenUnchanged(text: String, expectedToken: String): Boolean =
            guarded("accessibility.confirmed_click", false) {
                it.clickVisibleTextIfUnchanged(text.trim(), expectedToken)
            }
        fun readScreenText(): String =
            guarded("accessibility.read_screen_text", "") { it.readVisibleText() }
        fun readScreenUiSummary(): String =
            guarded("accessibility.read_screen_ui_summary", "") { it.readVisibleUiSummary() }
        fun readUnlabeledIconBounds(): List<Rect> =
            guarded("accessibility.read_unlabeled_icon_bounds", emptyList()) {
                it.readVisibleUnlabeledIconBounds()
            }
        fun clickText(text: String): Boolean =
            guarded("accessibility.click_text", false) { it.clickVisibleText(text.trim()) }
        fun setText(fieldLabel: String, value: String): Boolean =
            guarded("accessibility.set_text", false) { it.setTextInField(fieldLabel.trim(), value) }
        fun searchCurrentApp(query: String): Boolean =
            guarded("accessibility.search_current_app", false) { it.searchVisibleApp(query.trim()) }
        fun controlMedia(action: String): Boolean =
            guarded("accessibility.control_media", false) { it.controlMedia(action) }
        fun seekBySeconds(offsetSeconds: Long): Boolean =
            guarded("accessibility.seek_media", false) { it.seekBySeconds(offsetSeconds) }
        fun longPressText(text: String): Boolean =
            guarded("accessibility.long_press_text", false) { it.longPressVisibleText(text.trim()) }
        fun doubleTapText(text: String): Boolean =
            guarded("accessibility.double_tap_text", false) { it.doubleTapVisibleText(text.trim()) }
        fun scrollForward(): Boolean =
            guarded("accessibility.scroll_forward", false) { it.scroll(true) }
        fun scrollBackward(): Boolean =
            guarded("accessibility.scroll_backward", false) { it.scroll(false) }
        fun scrollByCount(forward: Boolean, count: Int): Int =
            guarded("accessibility.scroll_repeatedly", 0) {
                it.scrollRepeatedly(forward, count.coerceIn(1, 5))
            }
        fun goBack(): Boolean =
            guarded("accessibility.global_back", false) { it.global(GLOBAL_ACTION_BACK) }
        fun showRecentApps(): Boolean =
            guarded("accessibility.show_recents", false) { it.showRecentApps() }
        fun takeScreenshot(): Boolean =
            guarded("accessibility.take_screenshot", false) { it.takeSystemScreenshot() }
        fun copyScreenText(): Boolean =
            guarded("accessibility.copy_screen_text", false) { it.copyVisibleScreenText() }
        fun pasteClipboardText(): Boolean =
            guarded("accessibility.paste_text", false) { it.pasteClipboardText() }
        fun clearFocusedTextField(): Boolean =
            guarded("accessibility.clear_text_field", false) { it.clearFocusedTextField() }
        fun performTextHistoryAction(redo: Boolean): Boolean =
            guarded("accessibility.text_history_action", false) { it.performFocusedTextHistoryAction(redo) }
        fun selectAllFocusedText(): Boolean =
            guarded("accessibility.select_all_text", false) { it.selectAllFocusedText() }
        fun copySelectedText(): Boolean =
            guarded("accessibility.copy_selected_text", false) { it.copySelectedFocusedText() }
        fun cutSelectedText(): Boolean =
            guarded("accessibility.cut_selected_text", false) { it.cutSelectedFocusedText() }
        fun replaceSelectedText(replacement: String): Boolean =
            guarded("accessibility.replace_selected_text", false) { it.replaceSelectedFocusedText(replacement) }
        fun selectQuotedTextAtCursor(): Boolean =
            guarded("accessibility.select_quoted_text", false) { it.selectQuotedTextAtCursor() }
        fun selectAdjacentWord(forward: Boolean): Boolean =
            guarded("accessibility.select_adjacent_word", false) { it.selectAdjacentWord(forward) }
        fun selectAdjacentSentence(forward: Boolean): Boolean =
            guarded("accessibility.select_adjacent_sentence", false) { it.selectAdjacentSentence(forward) }
        fun selectBracketedTextAtCursor(): Boolean =
            guarded("accessibility.select_bracketed_text", false) { it.selectBracketedTextAtCursor() }
        fun selectCurrentSentence(): Boolean =
            guarded("accessibility.select_current_sentence", false) { it.selectCurrentSentence() }
        fun selectCurrentParagraph(): Boolean =
            guarded("accessibility.select_current_paragraph", false) { it.selectCurrentParagraph() }
        fun selectAdjacentParagraph(forward: Boolean): Boolean =
            guarded("accessibility.select_adjacent_paragraph", false) { it.selectAdjacentParagraph(forward) }
        fun selectCurrentLine(): Boolean =
            guarded("accessibility.select_current_line", false) { it.selectCurrentLine() }
        fun selectAdjacentLine(forward: Boolean): Boolean =
            guarded("accessibility.select_adjacent_line", false) { it.selectAdjacentLine(forward) }
        fun moveCursorByLine(forward: Boolean): Boolean =
            guarded("accessibility.move_cursor_by_line", false) { it.moveFocusedCursorByLine(forward) }
        fun moveCursorByParagraph(forward: Boolean): Boolean =
            guarded("accessibility.move_cursor_by_paragraph", false) { it.moveFocusedCursorByParagraph(forward) }
        fun moveCursorBySentence(forward: Boolean): Boolean =
            guarded("accessibility.move_cursor_by_sentence", false) { it.moveFocusedCursorBySentence(forward) }
        fun moveCursorToLineEdge(toEnd: Boolean): Boolean =
            guarded("accessibility.move_cursor_to_line_edge", false) { it.moveFocusedCursorToLineEdge(toEnd) }
        fun selectWordAtCursor(): Boolean =
            guarded("accessibility.select_word_at_cursor", false) { it.selectWordAtCursor() }
        fun selectExactText(phrase: String): Boolean =
            guarded("accessibility.select_exact_text", false) { it.selectExactFocusedText(phrase) }
        fun moveCursorByCharacter(forward: Boolean): Boolean =
            guarded("accessibility.move_cursor_by_character", false) { it.moveFocusedCursorByCharacter(forward) }
        fun deleteCharacter(forward: Boolean): Boolean =
            guarded("accessibility.delete_character", false) { it.deleteFocusedCharacter(forward) }
        fun deleteWord(forward: Boolean): Boolean =
            guarded("accessibility.delete_word", false) { it.deleteFocusedWord(forward) }
        fun moveCursorByWord(forward: Boolean): Boolean =
            guarded("accessibility.move_cursor_by_word", false) { it.moveFocusedCursorByWord(forward) }
        fun moveCursorToStart(): Boolean =
            guarded("accessibility.move_cursor_to_start", false) { it.moveFocusedCursor(false) }
        fun moveCursorToEnd(): Boolean =
            guarded("accessibility.move_cursor_to_end", false) { it.moveFocusedCursor(true) }
        fun selectFromCursorToStart(): Boolean =
            guarded("accessibility.select_to_start", false) { it.selectFromCursorToEdge(false) }
        fun selectFromCursorToEnd(): Boolean =
            guarded("accessibility.select_to_end", false) { it.selectFromCursorToEdge(true) }
        fun goHome(): Boolean =
            guarded("accessibility.global_home", false) { it.global(GLOBAL_ACTION_HOME) }
        fun showNotifications(): Boolean =
            guarded("accessibility.show_notifications", false) { it.global(GLOBAL_ACTION_NOTIFICATIONS) }
        fun showQuickSettings(): Boolean =
            guarded("accessibility.show_quick_settings", false) { it.global(GLOBAL_ACTION_QUICK_SETTINGS) }
        fun swipeUp(): Boolean =
            guarded("accessibility.swipe_up", false) { it.swipeScreen(true) }
        fun swipeDown(): Boolean =
            guarded("accessibility.swipe_down", false) { it.swipeScreen(false) }
        fun swipeLeft(): Boolean =
            guarded("accessibility.swipe_left", false) { it.swipeHorizontal(true) }
        fun swipeRight(): Boolean =
            guarded("accessibility.swipe_right", false) { it.swipeHorizontal(false) }
        fun pinchZoom(zoomIn: Boolean): Boolean =
            guarded("accessibility.pinch_zoom", false) { it.pinchZoom(zoomIn) }
    }
}
