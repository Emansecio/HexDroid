package io.emansec.hex.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.emansec.hex.data.DeliveryMode
import java.util.Locale

data class InjectionResult(
    val mode: DeliveryMode,
    val targetAppLabel: String,
    val targetPackage: String? = null,
    val prefixBeforeCursor: String = "",
    val suffixAfterCursor: String = "",
    val injectedText: String = "",
    val fullFieldText: String = ""
)

enum class CapitalizationContext {
    SENTENCE_START,
    CONTINUATION
}

/**
 * Snapshot of an active editable field taken when dictation begins, enabling live streaming
 * text updates inside the input field while the user holds the bubble and clean revert on cancel.
 */
data class LiveInsertionSession(
    val targetPackage: String?,
    val prefixBeforeCursor: String,
    val suffixAfterCursor: String,
    var lastWrittenFullText: String,
    var hasInjectedAnyLive: Boolean = false
)

object TextInjector {

    private val NO_LEADING_SPACE_CHARS = setOf(',', '.', '!', '?', ';', ':', ')', ']', '}', '\n')
    private val NO_SPACE_AFTER_PREFIX_CHARS = setOf('(', '[', '{', '"', '“', '‘', '/', '\n', '\r')
    private val TRAILING_CLOSING_CHARS = setOf('"', '\'', '”', '’', '»', ')', ']', '}')
    private val OPENING_PUNCT_CHARS = setOf('"', '\'', '“', '‘', '«', '(', '[', '{', '¿', '¡')
    private val SENTENCE_END_CHARS = setOf('.', '!', '?', '…', '\n', '\r')
    private val ENGLISH_I_CONTRACTIONS = setOf("I", "I'm", "I've", "I'll", "I'd", "I’m", "I’ve", "I’ll", "I’d")
    // Common chat/search placeholder strings exposed in AccessibilityNodeInfo.text by custom
    // EditText subclasses (e.g., WhatsApp MentionableEntry) even when isShowingHintText is false.
    private val KNOWN_EMPTY_INPUT_HINTS = setOf(
        "mensagem",
        "message",
        "digite uma mensagem",
        "escreva uma mensagem",
        "enviar mensagem",
        "type a message",
        "write a message",
        "send a message",
        "comentar",
        "adicione um comentário",
        "add a comment",
        "pesquisar",
        "search"
    )

    /**
     * Resolves the true user-entered text of an editable node, filtering out placeholder/hint
     * strings even when custom EditTexts (such as WhatsApp) report isShowingHintText = false.
     */
    fun resolveEditableBaseText(
        existingText: String,
        isShowingHint: Boolean,
        hintText: String? = null,
        contentDescription: String? = null,
        selectionStart: Int = -1,
        selectionEnd: Int = -1
    ): String {
        if (isShowingHint || existingText.isEmpty()) return ""
        val trimmedExisting = existingText.trim()
        if (trimmedExisting.isEmpty()) return existingText

        val trimmedHint = hintText?.trim()
        if (!trimmedHint.isNullOrEmpty() && trimmedExisting.equals(trimmedHint, ignoreCase = true)) {
            return ""
        }

        val noCaretAfterText = selectionStart <= 0 && selectionEnd <= 0
        val trimmedDesc = contentDescription?.trim()
        if (noCaretAfterText &&
            !trimmedDesc.isNullOrEmpty() &&
            trimmedExisting.equals(trimmedDesc, ignoreCase = true)
        ) {
            return ""
        }

        if (noCaretAfterText && trimmedExisting.lowercase(Locale.ROOT) in KNOWN_EMPTY_INPUT_HINTS) {
            return ""
        }

        return existingText
    }

    private fun extractEditableBaseText(node: AccessibilityNodeInfo): String {
        val existing = node.text?.toString() ?: ""
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else {
            null
        }
        return resolveEditableBaseText(
            existingText = existing,
            isShowingHint = node.isShowingHintText,
            hintText = hint,
            contentDescription = node.contentDescription?.toString(),
            selectionStart = node.textSelectionStart,
            selectionEnd = node.textSelectionEnd
        )
    }

    /**
     * Determines whether text inserted immediately after [prefixBeforeCursor] begins a new
     * sentence/paragraph (uppercase) or continues an already-started sentence (lowercase).
     */
    fun detectCapitalizationContext(prefixBeforeCursor: String): CapitalizationContext {
        if (prefixBeforeCursor.isEmpty()) return CapitalizationContext.SENTENCE_START
        var idx = prefixBeforeCursor.length - 1
        while (idx >= 0) {
            val ch = prefixBeforeCursor[idx]
            if (ch == '\n' || ch == '\r') {
                return CapitalizationContext.SENTENCE_START
            }
            if (ch == ' ' || ch == '\t' || ch == '\u00A0') {
                idx--
                continue
            }
            break
        }
        // Skip closing quotes/brackets right after terminal punctuation (e.g., `." ` or `!) `)
        while (idx >= 0 && prefixBeforeCursor[idx] in TRAILING_CLOSING_CHARS) {
            idx--
        }
        if (idx < 0) return CapitalizationContext.SENTENCE_START
        return if (prefixBeforeCursor[idx] in SENTENCE_END_CHARS) {
            CapitalizationContext.SENTENCE_START
        } else {
            CapitalizationContext.CONTINUATION
        }
    }

    /**
     * Ensures sentence-internal capitalization after `. ! ? …` and paragraph breaks `\n`, and
     * adjusts the opening word according to [context] while preserving acronyms/brands/English "I".
     */
    fun formatDictatedTextForContext(
        dictatedText: String,
        context: CapitalizationContext,
        hasLowercaseSuffix: Boolean = false,
        preservedProperWords: Set<String> = emptySet()
    ): String {
        var text = normalizeInternalSentenceCase(dictatedText.trim())
        if (text.isEmpty()) return ""

        // When splicing mid-sentence before lowercase continuation text (e.g. "Vamos |hoje"),
        // drop a single auto-inserted trailing period so the sentence flows naturally.
        if (hasLowercaseSuffix && text.endsWith(".") && !text.endsWith("..")) {
            text = text.dropLast(1).trimEnd()
            if (text.isEmpty()) return ""
        }

        val firstLetterIdx = findOpeningLetterIndex(text) ?: return text
        val wordEnd = findWordEnd(text, firstLetterIdx)
        val firstWord = text.substring(firstLetterIdx, wordEnd)

        return when (context) {
            CapitalizationContext.SENTENCE_START -> {
                val ch = text[firstLetterIdx]
                if (ch.isLowerCase()) {
                    text.substring(0, firstLetterIdx) +
                        ch.titlecase(Locale.getDefault()) +
                        text.substring(firstLetterIdx + 1)
                } else {
                    text
                }
            }
            CapitalizationContext.CONTINUATION -> {
                if (shouldPreserveInitialCapital(firstWord, preservedProperWords)) {
                    text
                } else {
                    val ch = text[firstLetterIdx]
                    if (ch.isUpperCase()) {
                        text.substring(0, firstLetterIdx) +
                            ch.lowercase(Locale.getDefault()) +
                            text.substring(firstLetterIdx + 1)
                    } else {
                        text
                    }
                }
            }
        }
    }

    private fun normalizeInternalSentenceCase(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        var capitalizeNext = false
        var sawTerminal = false
        var dotRun = 0
        var sawSeparatorAfterTerminal = false

        for (i in input.indices) {
            val ch = input[i]
            when {
                ch == '\n' || ch == '\r' -> {
                    sb.append(ch)
                    capitalizeNext = true
                    sawTerminal = false
                    dotRun = 0
                    sawSeparatorAfterTerminal = false
                }
                ch == '.' -> {
                    sb.append(ch)
                    dotRun++
                    sawTerminal = dotRun == 1
                    sawSeparatorAfterTerminal = false
                }
                ch == '!' || ch == '?' -> {
                    sb.append(ch)
                    dotRun = 0
                    sawTerminal = true
                    sawSeparatorAfterTerminal = false
                }
                ch in TRAILING_CLOSING_CHARS && sawTerminal && !sawSeparatorAfterTerminal -> {
                    sb.append(ch)
                }
                ch == ' ' || ch == '\t' || ch == '\u00A0' -> {
                    sb.append(ch)
                    if (sawTerminal) {
                        sawSeparatorAfterTerminal = true
                        capitalizeNext = true
                    }
                    dotRun = 0
                }
                ch in OPENING_PUNCT_CHARS -> {
                    sb.append(ch)
                    dotRun = 0
                }
                ch.isLetter() -> {
                    if (capitalizeNext && ch.isLowerCase()) {
                        sb.append(ch.titlecase(Locale.getDefault()))
                    } else {
                        sb.append(ch)
                    }
                    capitalizeNext = false
                    sawTerminal = false
                    dotRun = 0
                    sawSeparatorAfterTerminal = false
                }
                else -> {
                    sb.append(ch)
                    capitalizeNext = false
                    sawTerminal = false
                    dotRun = 0
                    sawSeparatorAfterTerminal = false
                }
            }
        }
        return sb.toString()
    }

    private fun findOpeningLetterIndex(text: String): Int? {
        for (i in text.indices) {
            val ch = text[i]
            if (ch.isLetter()) return i
            if (ch in OPENING_PUNCT_CHARS || ch.isWhitespace()) continue
            return null
        }
        return null
    }

    private fun findWordEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && (text[i].isLetterOrDigit() || text[i] == '\'' || text[i] == '’')) {
            i++
        }
        return i
    }

    private fun shouldPreserveInitialCapital(
        word: String,
        preservedProperWords: Set<String> = emptySet()
    ): Boolean {
        if (word.isEmpty()) return false
        if (word in ENGLISH_I_CONTRACTIONS) return true
        if (preservedProperWords.any { it.equals(word, ignoreCase = true) }) return true
        // Preserve acronyms ("API", "ADB", "CPU") and CamelCase brands ("WhatsApp", "GitHub")
        return word.drop(1).any { it.isUpperCase() }
    }

    fun spliceAroundAnchor(
        prefixBeforeCursor: String,
        suffixAfterCursor: String,
        dictatedText: String,
        isFinal: Boolean = true,
        preservedProperWords: Set<String> = emptySet()
    ): Pair<String, Int> {
        val trimmedRaw = dictatedText.trim()
        if (trimmedRaw.isEmpty()) {
            return (prefixBeforeCursor + suffixAfterCursor) to prefixBeforeCursor.length
        }

        val firstSuffixNonSpace = suffixAfterCursor.firstOrNull { !it.isWhitespace() }
        val hasLowercaseSuffix = isFinal && firstSuffixNonSpace != null && firstSuffixNonSpace.isLowerCase()

        val capContext = detectCapitalizationContext(prefixBeforeCursor)
        val formatted = formatDictatedTextForContext(
            dictatedText = trimmedRaw,
            context = capContext,
            hasLowercaseSuffix = hasLowercaseSuffix,
            preservedProperWords = preservedProperWords
        )
        if (formatted.isEmpty()) {
            return (prefixBeforeCursor + suffixAfterCursor) to prefixBeforeCursor.length
        }

        val lastPrefixChar = prefixBeforeCursor.lastOrNull()
        val needsLeadingSpace = lastPrefixChar != null &&
            !lastPrefixChar.isWhitespace() &&
            lastPrefixChar !in NO_SPACE_AFTER_PREFIX_CHARS &&
            formatted.first() !in NO_LEADING_SPACE_CHARS

        val firstSuffixChar = suffixAfterCursor.firstOrNull()
        val needsTrailingSpace = firstSuffixChar != null &&
            !firstSuffixChar.isWhitespace() &&
            firstSuffixChar !in NO_LEADING_SPACE_CHARS &&
            !formatted.last().isWhitespace()

        val insertion = buildString {
            if (needsLeadingSpace) append(' ')
            append(formatted)
            if (needsTrailingSpace) append(' ')
        }

        val spliced = prefixBeforeCursor + insertion + suffixAfterCursor
        val caret = prefixBeforeCursor.length + insertion.length
        return spliced to caret
    }

    fun spliceDictatedText(
        existingText: String,
        isShowingHint: Boolean,
        selectionStart: Int,
        selectionEnd: Int,
        dictatedText: String,
        hintText: String? = null,
        contentDescription: String? = null
    ): Pair<String, Int> {
        val base = resolveEditableBaseText(
            existingText = existingText,
            isShowingHint = isShowingHint,
            hintText = hintText,
            contentDescription = contentDescription,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd
        )
        val hasValidSelection = selectionStart >= 0 &&
            selectionEnd >= 0 &&
            selectionStart <= base.length &&
            selectionEnd <= base.length

        val start = if (hasValidSelection) minOf(selectionStart, selectionEnd) else base.length
        val end = if (hasValidSelection) maxOf(selectionStart, selectionEnd) else base.length

        return spliceAroundAnchor(
            prefixBeforeCursor = base.substring(0, start),
            suffixAfterCursor = base.substring(end),
            dictatedText = dictatedText,
            isFinal = true
        )
    }

    fun beginLiveInsertionSession(): LiveInsertionSession? {
        val a11y = HexAccessibilityService.activeInstance ?: return null
        val targetNode = locateActiveEditableNode(a11y) ?: return null
        if (!supportsSetText(targetNode)) return null

        val base = extractEditableBaseText(targetNode)
        val selStart = targetNode.textSelectionStart
        val selEnd = targetNode.textSelectionEnd
        val hasValidSelection = selStart >= 0 && selEnd >= 0 && selStart <= base.length && selEnd <= base.length
        val start = if (hasValidSelection) minOf(selStart, selEnd) else base.length
        val end = if (hasValidSelection) maxOf(selStart, selEnd) else base.length

        return LiveInsertionSession(
            targetPackage = targetNode.packageName?.toString(),
            prefixBeforeCursor = base.substring(0, start),
            suffixAfterCursor = base.substring(end),
            lastWrittenFullText = base,
            hasInjectedAnyLive = false
        )
    }

    fun updateLiveInsertion(
        session: LiveInsertionSession,
        liveTranscript: String,
        isFinal: Boolean,
        preservedProperWords: Set<String> = emptySet()
    ): Boolean {
        val cleaned = if (!isFinal) {
            liveTranscript.trim().removeSuffix("...").trimEnd()
        } else {
            liveTranscript.trim()
        }
        if (cleaned.isEmpty()) return false

        val a11y = HexAccessibilityService.activeInstance ?: return false
        val targetNode = locateActiveEditableNode(a11y) ?: return false
        if (!supportsSetText(targetNode)) return false
        if (session.targetPackage != null && targetNode.packageName?.toString() != session.targetPackage) {
            return false
        }

        val (newFullText, newCaret) = spliceAroundAnchor(
            prefixBeforeCursor = session.prefixBeforeCursor,
            suffixAfterCursor = session.suffixAfterCursor,
            dictatedText = cleaned,
            isFinal = isFinal,
            preservedProperWords = preservedProperWords
        )

        if (session.hasInjectedAnyLive && newFullText == session.lastWrittenFullText) {
            return true
        }

        val setArgs = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                newFullText
            )
        }
        if (!targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
            return false
        }
        val selArgs = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCaret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCaret)
        }
        targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        session.lastWrittenFullText = newFullText
        session.hasInjectedAnyLive = true
        return true
    }

    fun revertLiveInsertion(session: LiveInsertionSession) {
        if (!session.hasInjectedAnyLive) return
        val a11y = HexAccessibilityService.activeInstance ?: return
        val targetNode = locateActiveEditableNode(a11y) ?: return
        if (!supportsSetText(targetNode)) return
        if (session.targetPackage != null && targetNode.packageName?.toString() != session.targetPackage) {
            return
        }
        val original = session.prefixBeforeCursor + session.suffixAfterCursor
        val setArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
            val caret = session.prefixBeforeCursor.length
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }
            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
        session.hasInjectedAnyLive = false
        session.lastWrittenFullText = original
    }

    fun finalizeLiveInsertion(
        context: Context,
        session: LiveInsertionSession?,
        transcript: String,
        alwaysCopyClipboard: Boolean,
        preservedProperWords: Set<String> = emptySet()
    ): InjectionResult {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) {
            if (session != null) revertLiveInsertion(session)
            return InjectionResult(DeliveryMode.SAVED_TO_CLIPBOARD, "Ctrl+V")
        }

        if (session != null && updateLiveInsertion(session, trimmed, isFinal = true, preservedProperWords = preservedProperWords)) {
            val formattedClip = formatDictatedTextForContext(
                dictatedText = trimmed,
                context = detectCapitalizationContext(session.prefixBeforeCursor),
                preservedProperWords = preservedProperWords
            )
            if (alwaysCopyClipboard) {
                copyToClipboard(context, formattedClip, markSensitive = false)
            }
            val label = resolveFriendlyAppName(context, session.targetPackage)
            return InjectionResult(
                mode = DeliveryMode.INJECTED_TO_CHAT,
                targetAppLabel = label,
                targetPackage = session.targetPackage,
                prefixBeforeCursor = session.prefixBeforeCursor,
                suffixAfterCursor = session.suffixAfterCursor,
                injectedText = formattedClip,
                fullFieldText = session.lastWrittenFullText
            )
        }

        return deliverTranscript(context, trimmed, alwaysCopyClipboard, preservedProperWords)
    }

    fun deliverTranscript(
        context: Context,
        transcript: String,
        alwaysCopyClipboard: Boolean,
        preservedProperWords: Set<String> = emptySet()
    ): InjectionResult {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) {
            return InjectionResult(DeliveryMode.SAVED_TO_CLIPBOARD, "Ctrl+V")
        }

        val standaloneFormatted = formatDictatedTextForContext(
            dictatedText = trimmed,
            context = CapitalizationContext.SENTENCE_START,
            preservedProperWords = preservedProperWords
        )

        if (alwaysCopyClipboard) {
            copyToClipboard(context, standaloneFormatted, markSensitive = false)
        }

        val a11y = HexAccessibilityService.activeInstance
        if (a11y == null) {
            if (!alwaysCopyClipboard) {
                copyToClipboard(context, standaloneFormatted, markSensitive = false)
            }
            return InjectionResult(DeliveryMode.SAVED_TO_CLIPBOARD, "Ctrl+V")
        }

        val targetNode = locateActiveEditableNode(a11y)
        if (targetNode == null) {
            if (!alwaysCopyClipboard) {
                copyToClipboard(context, standaloneFormatted, markSensitive = false)
            }
            return InjectionResult(DeliveryMode.SAVED_TO_CLIPBOARD, "Ctrl+V")
        }

        val appLabel = resolveFriendlyAppName(context, targetNode.packageName?.toString())

        // Tier 1: Direct ACTION_SET_TEXT with cursor splicing, hint protection & contextual casing
        if (supportsSetText(targetNode)) {
            val base = extractEditableBaseText(targetNode)
            val selStart = targetNode.textSelectionStart
            val selEnd = targetNode.textSelectionEnd
            val hasValidSelection = selStart >= 0 && selEnd >= 0 && selStart <= base.length && selEnd <= base.length
            val start = if (hasValidSelection) minOf(selStart, selEnd) else base.length
            val end = if (hasValidSelection) maxOf(selStart, selEnd) else base.length
            val prefix = base.substring(0, start)
            val suffix = base.substring(end)
            val (newFullText, newCaret) = spliceAroundAnchor(
                prefixBeforeCursor = prefix,
                suffixAfterCursor = suffix,
                dictatedText = trimmed,
                isFinal = true,
                preservedProperWords = preservedProperWords
            )

            val setArgs = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    newFullText
                )
            }
            if (targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCaret)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCaret)
                }
                targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                val formattedSegment = formatDictatedTextForContext(
                    dictatedText = trimmed,
                    context = detectCapitalizationContext(prefix),
                    preservedProperWords = preservedProperWords
                )
                return InjectionResult(
                    mode = DeliveryMode.INJECTED_TO_CHAT,
                    targetAppLabel = appLabel,
                    targetPackage = targetNode.packageName?.toString(),
                    prefixBeforeCursor = prefix,
                    suffixAfterCursor = suffix,
                    injectedText = formattedSegment,
                    fullFieldText = newFullText
                )
            }
        }

        // Tier 2: ClipboardManager + ACTION_PASTE for WebViews / custom rich editors
        val base = extractEditableBaseText(targetNode)
        val selStart = targetNode.textSelectionStart.takeIf { it in 0..base.length } ?: base.length
        val pasteFormatted = formatDictatedTextForContext(
            dictatedText = trimmed,
            context = detectCapitalizationContext(base.substring(0, selStart)),
            preservedProperWords = preservedProperWords
        )
        copyToClipboard(context, pasteFormatted, markSensitive = true)
        if (!targetNode.isFocused) {
            targetNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        if (targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            return InjectionResult(DeliveryMode.INJECTED_TO_CHAT, appLabel)
        }

        // Tier 3: Guaranteed Clipboard fallback
        copyToClipboard(context, standaloneFormatted, markSensitive = false)
        return InjectionResult(DeliveryMode.SAVED_TO_CLIPBOARD, "Ctrl+V")
    }

    fun hasFocusedEditableField(): Boolean {
        val a11y = HexAccessibilityService.activeInstance ?: return false
        return locateActiveEditableNode(a11y) != null
    }

    /**
     * Lightweight O(1) focus probe used by passive accessibility events in standby so we never
     * traverse every window's full tree during normal scrolling/tapping in other apps.
     */
    fun hasFocusedEditableFast(
        service: AccessibilityService,
        eventSource: AccessibilityNodeInfo?
    ): Boolean {
        if (eventSource != null && isUsableEditable(eventSource)) {
            return true
        }
        val direct = runCatching {
            service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull()
        return direct != null && isUsableEditable(direct)
    }

    private fun locateActiveEditableNode(service: AccessibilityService): AccessibilityNodeInfo? {
        // 1. Direct active window input focus
        service.rootInActiveWindow?.let { root ->
            val direct = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            resolveEditableFromCandidate(direct)?.let { return it }
            findFocusedEditableRecursive(root, depth = 0)?.let { return it }
        }

        // 2. Interactive windows scan (excluding keyboard IME and accessibility overlays)
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
            .filter { w ->
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                    w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                    w.type != AccessibilityWindowInfo.TYPE_SYSTEM
            }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer }
            )

        for (win in windows) {
            val root = win.root ?: continue
            val direct = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            resolveEditableFromCandidate(direct)?.let { return it }
            findFocusedEditableRecursive(root, depth = 0)?.let { return it }
        }
        return null
    }

    private fun resolveEditableFromCandidate(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (isUsableEditable(node)) return node
        return findFocusedEditableRecursive(node, depth = 0)
    }

    private fun findFocusedEditableRecursive(
        node: AccessibilityNodeInfo?,
        depth: Int
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 14) return null
        if (node.isFocused && isUsableEditable(node)) {
            return node
        }
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            val hit = findFocusedEditableRecursive(child, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun isUsableEditable(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser || !node.isEnabled || node.isPassword) return false
        if (node.isEditable) return true
        val actions = node.actionList
        if (actions.any {
                it.id == AccessibilityNodeInfo.ACTION_SET_TEXT ||
                    it.id == AccessibilityNodeInfo.ACTION_PASTE
            }
        ) {
            return true
        }
        val cls = node.className?.toString().orEmpty()
        return cls.contains("EditText", ignoreCase = true)
    }

    private fun supportsSetText(node: AccessibilityNodeInfo): Boolean =
        node.isEditable || node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_SET_TEXT
        }

    fun copyToClipboard(context: Context, text: String, markSensitive: Boolean) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Hex Dictation", text)
        if (markSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
    }

    private fun resolveFriendlyAppName(context: Context, pkg: String?): String {
        if (pkg.isNullOrBlank()) return "Chat"
        if (pkg == context.packageName) return "Hex Sandbox"
        return runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() })
    }
}
