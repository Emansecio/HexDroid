package io.emansec.hex.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlin.math.max

data class SavedVocabEntry(
    val id: String = UUID.randomUUID().toString(),
    val term: String,
    val alias: String? = null,
    val addedAtMs: Long = System.currentTimeMillis()
)

data class LearnedWordStat(
    val normalizedKey: String,
    val displayForm: String,
    val count: Int,
    val lastUsedMs: Long
)

/**
 * Automatically learned ASR error correction observed when the user edits a dictated word
 * in the active text field before sending (or teaches a correction).
 */
data class AutoCorrectionRule(
    val id: String = UUID.randomUUID().toString(),
    val wrongPhrase: String,
    val rightPhrase: String,
    val contextHints: List<String> = emptyList(),
    val hits: Int = 1,
    val phoneticScore: Float = 1.0f,
    val requiresContext: Boolean = false,
    val lastUsedMs: Long = System.currentTimeMillis()
)

data class VocabContextPayload(
    val title: String = "",
    val caption: String = "",
    val description: String = ""
) {
    val isEmpty: Boolean
        get() = title.isBlank() && caption.isBlank() && description.isBlank()
}

data class LexiconSnapshot(
    val saved: List<SavedVocabEntry> = emptyList(),
    val learned: List<LearnedWordStat> = emptyList(),
    val autoCorrections: List<AutoCorrectionRule> = emptyList(),
    val appRecentTerms: Map<String, List<String>> = emptyMap(),
    val ignoredKeys: Set<String> = emptySet()
)

data class DetectedCorrection(
    val wrongPhrase: String,
    val rightPhrase: String,
    val contextHints: List<String>,
    val phoneticScore: Float,
    val requiresContext: Boolean
)

/**
 * Pure, 100% offline personal vocabulary, contextual error-memory, and automatic diff-learning engine:
 * 1) User-saved words, multi-word phrases, and phonetic alias corrections (`alias = Preferred`).
 * 2) Automatic passive learning of frequently spoken non-trivial words and per-app terms.
 * 3) Automatic post-dictation edit diffing with phonetic/orthographic similarity & anti-rewrite guards.
 * 4) Prioritized context payload generation (including live text before the cursor) for TinyASR's
 *    native Rust Aho-Corasick BPE shallow fusion.
 * 5) Word-boundary-safe preferred spelling, compound-split rescue (`fast api -> FastAPI`), and
 *    context-aware error correction.
 */
object PersonalLexiconLogic {

    private const val MAX_SAVED_ENTRIES = 160
    private const val MAX_LEARNED_STATS = 160
    private const val MAX_AUTO_CORRECTIONS = 80
    private const val MAX_APP_BUCKETS = 8
    private const val MAX_TERMS_PER_APP = 8
    private const val MAX_TITLE_ENTRIES = 24
    private const val MAX_CAPTION_ENTRIES = 24
    private const val MAX_DESC_ENTRIES = 12
    private const val MAX_FIELD_CONTEXT_CHARS = 240
    const val AUTO_LEARN_MIN_COUNT = 2

    private val WORD_TOKEN_REGEX = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\-]*")
    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

    // High-frequency PT + EN function/filler words skipped by passive auto-learning & context hints
    private val STOPWORDS = setOf(
        // Short common PT/EN words
        "que", "com", "por", "não", "nao", "sim", "mas", "uma", "uns", "umas", "dos", "das",
        "nos", "nas", "aos", "seu", "sua", "seus", "suas", "meu", "minha", "meus", "minhas",
        "ele", "ela", "eles", "elas", "nós", "voce", "the", "and", "for", "are", "but", "not",
        "you", "all", "can", "had", "her", "was", "one", "our", "out", "has", "his", "how",
        // Portuguese common function words & conversational fillers
        "para", "como", "mais", "muito", "muita", "muitos", "muitas", "você", "voces", "vocês",
        "isso", "isto", "esse", "essa", "esses", "essas", "este", "esta", "estes", "estas",
        "aqui", "agora", "também", "tambem", "depois", "antes", "quando", "porque", "porquê",
        "então", "entao", "sobre", "estou", "está", "estao", "estão", "estava", "estavam",
        "tenho", "temos", "tinha", "pode", "podem", "posso", "podia", "fazer", "fazendo", "feito",
        "coisa", "coisas", "gente", "tudo", "nada", "hoje", "ontem", "amanhã", "amanha",
        "obrigado", "obrigada", "beleza", "valeu", "certo", "certeza", "verdade", "sempre",
        "nunca", "ainda", "melhor", "pior", "maior", "menor", "outro", "outra", "outros", "outras",
        "mesmo", "mesma", "mesmos", "mesmas", "todos", "todas", "cada", "qual", "quais", "onde",
        "quem", "assim", "entre", "pelo", "pela", "pelos", "pelas", "nessa", "nesse", "nesta",
        "neste", "dessa", "desse", "desta", "deste", "numa", "numas", "fala", "falar", "falando",
        "disse", "dizer", "olha", "olhar", "acho", "achar", "parece", "sabe", "saber", "quero",
        "queria", "preciso", "precisa", "vamos", "foram", "seria", "tinha", "fiquei", "ficou", "ficar",
        "deixa", "deixar", "colocar", "mandar", "mandei", "passar", "passei", "chegar", "chegou",
        "voltar", "voltou", "tempo", "hora", "horas", "dias", "semana", "parte", "lado", "caso",
        "jeito", "forma", "tipo", "pois", "entendi", "tranquilo", "perfeito", "legal", "show",
        "cara", "pessoal", "galera", "tarde", "noite", "manha", "manhã", "favor", "manda",
        "mande", "qualquer", "algum", "alguma", "alguns", "algumas",
        "nenhum", "nenhuma", "pouco", "pouca", "quase", "tanto", "tanta", "logo", "apenas",
        "somente", "durante", "através", "atraves", "contra", "desde", "enquanto", "embora",
        "porém", "porem", "contudo", "todavia", "portanto", "senão", "senao", "menos", "demais",
        // English common function words
        "with", "that", "this", "from", "have", "they", "them", "their", "there", "these", "those",
        "would", "could", "should", "about", "which", "where", "when", "what", "your", "yours",
        "will", "been", "were", "some", "into", "more", "very", "also", "then", "than", "only",
        "even", "still", "well", "good", "right", "know", "think", "want", "need", "make", "made",
        "going", "really", "actually", "something", "anything", "everything", "nothing", "just",
        "like", "here", "over", "under", "after", "before", "because", "while", "through", "between",
        "being", "doing", "done", "does", "didn", "dont", "cant", "wont", "please", "thanks",
        "thank", "hello", "okay", "sure", "great", "nice", "yeah", "time", "today", "tomorrow"
    )

    data class ParsedEntryInput(
        val term: String,
        val alias: String?
    )

    internal data class CompiledRule(
        val regex: Regex,
        val replacement: String,
        val preserveSentenceStartCase: Boolean,
        val requiresContext: Boolean = false,
        val contextHints: Set<String> = emptySet()
    )

    internal data class CompiledBundle(
        val rules: List<CompiledRule>,
        val compoundSplitMap: Map<String, String> // folded-nospace -> exact preferred term ("fastapi" -> "FastAPI")
    )

    /**
     * Parses user input supporting either a direct word/phrase ("Supabase", "Claude Code")
     * or an explicit spoken-alias correction ("eman seque = Emansec" / "clode -> Claude").
     */
    fun parseUserInput(raw: String): ParsedEntryInput? {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.length < 2) return null

        val arrowSplit = when {
            cleaned.contains("=>") -> cleaned.split("=>", limit = 2)
            cleaned.contains("->") -> cleaned.split("->", limit = 2)
            cleaned.contains("=") -> cleaned.split("=", limit = 2)
            else -> null
        }

        if (arrowSplit != null && arrowSplit.size == 2) {
            val alias = arrowSplit[0].trim().replace(Regex("\\s+"), " ")
            val term = arrowSplit[1].trim().replace(Regex("\\s+"), " ")
            if (alias.length < 2 || term.length < 2) return null
            if (alias.equals(term, ignoreCase = true)) {
                return ParsedEntryInput(term = term, alias = null)
            }
            return ParsedEntryInput(term = term.take(48), alias = alias.take(48))
        }

        return ParsedEntryInput(term = cleaned.take(48), alias = null)
    }

    fun upsertSaved(
        current: LexiconSnapshot,
        term: String,
        alias: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        val cleanTerm = term.trim().replace(Regex("\\s+"), " ")
        if (cleanTerm.length < 2) return current
        val cleanAlias = alias?.trim()?.replace(Regex("\\s+"), " ")
            ?.takeIf { it.length >= 2 && !it.equals(cleanTerm, ignoreCase = true) }

        val normTerm = cleanTerm.lowercase(Locale.ROOT)
        val normAlias = cleanAlias?.lowercase(Locale.ROOT)

        val filteredSaved = current.saved.filterNot { existing ->
            existing.term.equals(cleanTerm, ignoreCase = true) &&
                existing.alias?.lowercase(Locale.ROOT) == normAlias
        }

        val entry = SavedVocabEntry(
            term = cleanTerm,
            alias = cleanAlias,
            addedAtMs = nowMs
        )
        val nextSaved = (listOf(entry) + filteredSaved).take(MAX_SAVED_ENTRIES)
        val nextLearned = current.learned.filterNot { it.normalizedKey == normTerm }
        val nextAuto = if (normAlias != null) {
            current.autoCorrections.filterNot {
                it.wrongPhrase.equals(cleanAlias, ignoreCase = true) &&
                    it.rightPhrase.equals(cleanTerm, ignoreCase = true)
            }
        } else {
            current.autoCorrections
        }
        val nextIgnored = current.ignoredKeys - normTerm - (normAlias?.let { setOf("fix:$it") } ?: emptySet())
        return current.copy(
            saved = nextSaved,
            learned = nextLearned,
            autoCorrections = nextAuto,
            ignoredKeys = nextIgnored
        )
    }

    fun removeSaved(current: LexiconSnapshot, entryId: String): LexiconSnapshot {
        val nextSaved = current.saved.filterNot { it.id == entryId }
        if (nextSaved.size == current.saved.size) return current
        return current.copy(saved = nextSaved)
    }

    fun dismissLearned(current: LexiconSnapshot, normalizedKey: String): LexiconSnapshot {
        val key = normalizedKey.lowercase(Locale.ROOT)
        val nextLearned = current.learned.filterNot { it.normalizedKey == key }
        val nextIgnored = (current.ignoredKeys + key).toList().takeLast(300).toSet()
        return current.copy(learned = nextLearned, ignoredKeys = nextIgnored)
    }

    fun promoteLearnedToSaved(
        current: LexiconSnapshot,
        normalizedKey: String,
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        val stat = current.learned.firstOrNull { it.normalizedKey == normalizedKey.lowercase(Locale.ROOT) }
            ?: return current
        return upsertSaved(current, term = stat.displayForm, alias = null, nowMs = nowMs)
    }

    fun promoteAutoCorrectionToSaved(
        current: LexiconSnapshot,
        ruleId: String,
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        val rule = current.autoCorrections.firstOrNull { it.id == ruleId } ?: return current
        val nextAuto = current.autoCorrections.filterNot { it.id == ruleId }
        val alias = if (rule.wrongPhrase.equals(rule.rightPhrase, ignoreCase = true)) null else rule.wrongPhrase
        return upsertSaved(
            current = current.copy(autoCorrections = nextAuto),
            term = rule.rightPhrase,
            alias = alias,
            nowMs = nowMs
        )
    }

    fun dismissAutoCorrection(current: LexiconSnapshot, ruleId: String): LexiconSnapshot {
        val rule = current.autoCorrections.firstOrNull { it.id == ruleId } ?: return current
        val nextAuto = current.autoCorrections.filterNot { it.id == ruleId }
        val ignoreKey = "fix:${rule.wrongPhrase.lowercase(Locale.ROOT)}"
        val nextIgnored = (current.ignoredKeys + ignoreKey).toList().takeLast(300).toSet()
        return current.copy(autoCorrections = nextAuto, ignoredKeys = nextIgnored)
    }

    /**
     * Automatically detects localized ASR error corrections when the user edits an injected
     * dictation inside a chat/input field before sending.
     *
     * Guards against false positives:
     * - Ignores full message clears (Send button) or major rewrites (>45% tokens replaced).
     * - Restricts each diff hunk to 1..3 words.
     * - Requires phonetic/orthographic similarity so semantic mind-changes ("amanhã -> quinta")
     *   are rejected while ASR mishearings ("super base -> Supabase", "eman seque -> Emansec",
     *   "clode -> Claude", "voce -> você") are captured cleanly with surrounding context words.
     */
    fun extractAutomaticCorrections(
        dictatedText: String,
        editedText: String,
        fieldPrefixBefore: String = ""
    ): List<DetectedCorrection> {
        val orig = dictatedText.trim()
        val edited = editedText.trim()
        if (orig.isEmpty() || edited.isEmpty() || orig == edited) return emptyList()

        val origTokens = WORD_TOKEN_REGEX.findAll(orig).map { it.value.trim('\'', '’', '-') }
            .filter { it.isNotEmpty() }.toList()
        val editTokens = WORD_TOKEN_REGEX.findAll(edited).map { it.value.trim('\'', '’', '-') }
            .filter { it.isNotEmpty() }.toList()

        if (origTokens.isEmpty() || editTokens.isEmpty()) return emptyList()

        // Find longest common prefix and suffix (exact case/diacritic equality so casing & accent fixes are caught!)
        var prefixLen = 0
        val minLen = minOf(origTokens.size, editTokens.size)
        while (prefixLen < minLen && origTokens[prefixLen] == editTokens[prefixLen]) {
            prefixLen++
        }

        var suffixLen = 0
        while (suffixLen < (minLen - prefixLen) &&
            origTokens[origTokens.size - 1 - suffixLen] == editTokens[editTokens.size - 1 - suffixLen]
        ) {
            suffixLen++
        }

        val origMidStart = prefixLen
        val origMidEnd = origTokens.size - suffixLen
        val editMidStart = prefixLen
        val editMidEnd = editTokens.size - suffixLen

        val origMid = origTokens.subList(origMidStart, origMidEnd)
        val editMid = editTokens.subList(editMidStart, editMidEnd)
        if (origMid.isEmpty() || editMid.isEmpty()) return emptyList()

        // Split middle span into localized hunks using exact interior LCS anchors first
        val (hunks, midAnchorCount) = extractLocalizedHunks(origMid, editMid, origMidStart, editMidStart)
        if (hunks.isEmpty()) return emptyList()

        // Anti-rewrite guard: count prefix + suffix + interior anchors so fixing 2 words in a short
        // sentence still passes, while full mind-changes / broad rewrites are cleanly rejected.
        val unchangedCount = prefixLen + suffixLen + midAnchorCount
        val maxTotal = max(origTokens.size, editTokens.size)
        if (maxTotal >= 4 && unchangedCount.toFloat() / maxTotal.toFloat() < 0.45f) {
            if (origMid.size > 3 || editMid.size > 3) return emptyList()
        }

        val prefixFieldWords = WORD_TOKEN_REGEX.findAll(fieldPrefixBefore)
            .map { it.value.trim('\'', '’', '-') }
            .filter { it.isNotEmpty() }
            .toList()

        val detected = ArrayList<DetectedCorrection>()
        for (hunk in hunks) {
            if (hunk.wrongTokens.isEmpty() || hunk.rightTokens.isEmpty()) continue
            if (hunk.wrongTokens.size > 3 || hunk.rightTokens.size > 3) continue

            val wrongPhrase = hunk.wrongTokens.joinToString(" ")
            val rightPhrase = hunk.rightTokens.joinToString(" ")
            if (wrongPhrase.length !in 2..40 || rightPhrase.length !in 2..40) continue
            if (wrongPhrase == rightPhrase) continue

            // Ignore trivial sentence-start capitalization-only tweaks on ordinary single words
            if (hunk.wrongStartIndex == 0 &&
                hunk.wrongTokens.size == 1 &&
                hunk.rightTokens.size == 1 &&
                wrongPhrase.equals(rightPhrase, ignoreCase = true) &&
                !rightPhrase.drop(1).any { it.isUpperCase() }
            ) {
                continue
            }

            // Compute phonetic & compound similarity (spaces stripped)
            val sim = phoneticSimilarity(wrongPhrase, rightPhrase)
            val isCaseOrAccentOrSplitFix = foldForComparison(wrongPhrase) == foldForComparison(rightPhrase)
            if (!isCaseOrAccentOrSplitFix && sim < 0.52f) continue

            // Collect up to 4 informative neighbor context words (±3 tokens + field prefix tail)
            val contextHints = collectContextHints(
                allTokens = editTokens,
                hunkStart = hunk.rightStartIndex,
                hunkEndExclusive = hunk.rightStartIndex + hunk.rightTokens.size,
                fieldPrefixWords = prefixFieldWords
            )

            // Guard single common stopwords from becoming unconditional global replacements
            val wrongIsSingleStopword = hunk.wrongTokens.size == 1 &&
                wrongPhrase.lowercase(Locale.ROOT) in STOPWORDS
            if (wrongIsSingleStopword && contextHints.isEmpty() && !isCaseOrAccentOrSplitFix) {
                continue
            }

            val highConfidence = isCaseOrAccentOrSplitFix || (sim >= 0.72f && !wrongIsSingleStopword)
            val requiresContext = !highConfidence

            detected.add(
                DetectedCorrection(
                    wrongPhrase = wrongPhrase,
                    rightPhrase = rightPhrase,
                    contextHints = contextHints,
                    phoneticScore = if (isCaseOrAccentOrSplitFix) 1.0f else sim,
                    requiresContext = requiresContext
                )
            )
        }
        return detected
    }

    /**
     * Records automatic post-dictation corrections extracted from a user's real-time field edit.
     * Also reinforces `rightPhrase` in auto-learned stats so TinyASR's native BPE biasing immediately
     * recognizes the corrected word on future dictations.
     */
    fun recordAutomaticCorrections(
        current: LexiconSnapshot,
        dictatedText: String,
        editedText: String,
        fieldPrefixBefore: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        val detected = extractAutomaticCorrections(dictatedText, editedText, fieldPrefixBefore)
        if (detected.isEmpty()) return current

        var updatedAuto = current.autoCorrections.toMutableList()
        var updatedLearned = current.learned
        var changed = false

        for (fix in detected) {
            val ignoreKey = "fix:${fix.wrongPhrase.lowercase(Locale.ROOT)}"
            if (ignoreKey in current.ignoredKeys) continue

            // Skip if an explicit user-saved rule already covers this exact pair
            val alreadySaved = current.saved.any {
                it.term == fix.rightPhrase &&
                    (it.alias?.equals(fix.wrongPhrase, ignoreCase = true) == true ||
                        it.term.equals(fix.wrongPhrase, ignoreCase = true))
            }
            if (alreadySaved) continue

            val existingIdx = updatedAuto.indexOfFirst {
                it.wrongPhrase.equals(fix.wrongPhrase, ignoreCase = true)
            }
            if (existingIdx >= 0) {
                val prev = updatedAuto[existingIdx]
                if (prev.rightPhrase.equals(fix.rightPhrase, ignoreCase = true)) {
                    val nextHits = (prev.hits + 1).coerceAtMost(999)
                    val mergedHints = (prev.contextHints + fix.contextHints)
                        .distinct()
                        .take(6)
                    val stillNeedsContext = prev.requiresContext && nextHits < 2
                    updatedAuto[existingIdx] = prev.copy(
                        rightPhrase = fix.rightPhrase,
                        contextHints = mergedHints,
                        hits = nextHits,
                        phoneticScore = max(prev.phoneticScore, fix.phoneticScore),
                        requiresContext = stillNeedsContext,
                        lastUsedMs = nowMs
                    )
                } else {
                    // User corrected the same wrong phrase to a newer preferred term
                    updatedAuto[existingIdx] = AutoCorrectionRule(
                        wrongPhrase = fix.wrongPhrase,
                        rightPhrase = fix.rightPhrase,
                        contextHints = fix.contextHints.take(6),
                        hits = 1,
                        phoneticScore = fix.phoneticScore,
                        requiresContext = fix.requiresContext,
                        lastUsedMs = nowMs
                    )
                }
            } else {
                updatedAuto.add(
                    0,
                    AutoCorrectionRule(
                        wrongPhrase = fix.wrongPhrase,
                        rightPhrase = fix.rightPhrase,
                        contextHints = fix.contextHints.take(6),
                        hits = 1,
                        phoneticScore = fix.phoneticScore,
                        requiresContext = fix.requiresContext,
                        lastUsedMs = nowMs
                    )
                )
            }
            changed = true

            // Also immediately boost rightPhrase's learned stat so TinyASR BPE biasing picks it up!
            val rightTokens = WORD_TOKEN_REGEX.findAll(fix.rightPhrase).map { it.value }.toList()
            if (rightTokens.size == 1 && isLearnableToken(rightTokens[0])) {
                val key = rightTokens[0].lowercase(Locale.ROOT)
                if (key !in current.ignoredKeys && current.saved.none { it.term.equals(rightTokens[0], ignoreCase = true) }) {
                    val existingStat = updatedLearned.firstOrNull { it.normalizedKey == key }
                    val nextStat = LearnedWordStat(
                        normalizedKey = key,
                        displayForm = rightTokens[0],
                        count = max(AUTO_LEARN_MIN_COUNT, (existingStat?.count ?: 0) + 1),
                        lastUsedMs = nowMs
                    )
                    updatedLearned = (listOf(nextStat) + updatedLearned.filterNot { it.normalizedKey == key })
                        .take(MAX_LEARNED_STATS)
                }
            }
        }

        if (!changed) return current

        val prunedAuto = updatedAuto
            .sortedWith(
                compareByDescending<AutoCorrectionRule> { !it.requiresContext }
                    .thenByDescending { it.hits }
                    .thenByDescending { it.lastUsedMs }
            )
            .take(MAX_AUTO_CORRECTIONS)

        return current.copy(
            learned = updatedLearned,
            autoCorrections = prunedAuto
        )
    }

    /**
     * Extracts learnable non-trivial words from a completed transcript, increments global frequency,
     * and records rare terms under the active [targetPackage] so app-specific jargon stays warm.
     */
    fun learnFromTranscript(
        current: LexiconSnapshot,
        transcript: String,
        targetPackage: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        if (transcript.isBlank()) return current

        val savedKeys = current.saved.map { it.term.lowercase(Locale.ROOT) }.toSet()
        val statsByKey = current.learned.associateBy { it.normalizedKey }.toMutableMap()
        val appFoundTerms = LinkedHashSet<String>()
        var changed = false

        var isSentenceStart = true
        val matches = WORD_TOKEN_REGEX.findAll(transcript).toList()
        var cursor = 0

        for (m in matches) {
            val gap = transcript.substring(cursor, m.range.first)
            if (gap.any { it == '.' || it == '!' || it == '?' || it == '\n' || it == '\r' }) {
                isSentenceStart = true
            }
            cursor = m.range.last + 1

            val rawWord = m.value.trim('\'', '’', '-')
            val atStart = isSentenceStart
            isSentenceStart = false

            if (!isLearnableToken(rawWord)) continue
            val key = rawWord.lowercase(Locale.ROOT)
            if (key in current.ignoredKeys) continue

            if (!targetPackage.isNullOrBlank() && isRareOrProperForm(rawWord)) {
                appFoundTerms.add(rawWord)
            }

            if (key in savedKeys) continue

            val existing = statsByKey[key]
            val candidateDisplay = chooseDisplayForm(
                existingDisplay = existing?.displayForm,
                observedWord = rawWord,
                observedAtSentenceStart = atStart
            )

            statsByKey[key] = if (existing == null) {
                LearnedWordStat(
                    normalizedKey = key,
                    displayForm = candidateDisplay,
                    count = 1,
                    lastUsedMs = nowMs
                )
            } else {
                existing.copy(
                    displayForm = candidateDisplay,
                    count = (existing.count + 1).coerceAtMost(9999),
                    lastUsedMs = nowMs
                )
            }
            changed = true
        }

        val updatedAppTerms = if (!targetPackage.isNullOrBlank() && appFoundTerms.isNotEmpty()) {
            changed = true
            val existingList = current.appRecentTerms[targetPackage].orEmpty()
            val merged = (appFoundTerms.toList() + existingList)
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_TERMS_PER_APP)
            val nextMap = LinkedHashMap<String, List<String>>()
            nextMap[targetPackage] = merged
            for ((pkg, terms) in current.appRecentTerms) {
                if (pkg != targetPackage && nextMap.size < MAX_APP_BUCKETS) {
                    nextMap[pkg] = terms
                }
            }
            nextMap
        } else {
            current.appRecentTerms
        }

        if (!changed) return current

        val pruned = statsByKey.values
            .sortedWith(
                compareByDescending<LearnedWordStat> { it.count >= AUTO_LEARN_MIN_COUNT }
                    .thenByDescending { it.count }
                    .thenByDescending { it.lastUsedMs }
            )
            .take(MAX_LEARNED_STATS)

        return current.copy(
            learned = pruned,
            appRecentTerms = updatedAppTerms
        )
    }

    fun extractCandidateWords(transcript: String, alreadySavedTerms: Set<String> = emptySet()): List<String> {
        if (transcript.isBlank()) return emptyList()
        val savedLower = alreadySavedTerms.map { it.lowercase(Locale.ROOT) }.toSet()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()

        for (m in WORD_TOKEN_REGEX.findAll(transcript)) {
            val w = m.value.trim('\'', '’', '-')
            if (!isLearnableToken(w)) continue
            val key = w.lowercase(Locale.ROOT)
            if (key in savedLower || !seen.add(key)) continue
            result.add(w)
            if (result.size >= 14) break
        }
        return result
    }

    /**
     * Builds the 3-tier biasing payload passed to `tinyasr_session_set_context`:
     * - `title` (2.0x): user-saved words/phrases + auto-learned corrected spellings, separated by `" | "`
     *   (prevents fake cross-entry bigrams while keeping real multi-word phrases intact).
     * - `caption` (1.3x): active app's recent rare terms + auto-learned frequent words (`count >= 2`).
     * - `description` (1.0x): live text right before/after the cursor in the open input field + recent rare words.
     */
    fun buildContextPayload(
        snapshot: LexiconSnapshot,
        includeAutoLearned: Boolean = true,
        fieldContextText: String = "",
        targetPackage: String? = null
    ): VocabContextPayload {
        val titleTerms = LinkedHashSet<String>()
        for (entry in snapshot.saved) {
            val t = entry.term.trim()
            if (t.length >= 2) titleTerms.add(t)
            if (titleTerms.size >= MAX_TITLE_ENTRIES) break
        }
        if (includeAutoLearned && titleTerms.size < MAX_TITLE_ENTRIES) {
            for (rule in snapshot.autoCorrections) {
                val r = rule.rightPhrase.trim()
                if (r.length >= 2 && titleTerms.none { it.equals(r, ignoreCase = true) }) {
                    titleTerms.add(r)
                    if (titleTerms.size >= MAX_TITLE_ENTRIES) break
                }
            }
        }
        val title = titleTerms.joinToString(" | ")

        val fieldSnippet = sanitizeFieldContext(fieldContextText)

        if (!includeAutoLearned) {
            return VocabContextPayload(
                title = title,
                description = fieldSnippet
            )
        }

        val captionTerms = LinkedHashSet<String>()
        if (!targetPackage.isNullOrBlank()) {
            snapshot.appRecentTerms[targetPackage].orEmpty().forEach { term ->
                if (captionTerms.size < MAX_CAPTION_ENTRIES) captionTerms.add(term)
            }
        }
        snapshot.learned
            .asSequence()
            .filter { it.count >= AUTO_LEARN_MIN_COUNT }
            .sortedWith(
                compareByDescending<LearnedWordStat> { it.count }
                    .thenByDescending { it.lastUsedMs }
            )
            .forEach { stat ->
                if (captionTerms.size < MAX_CAPTION_ENTRIES &&
                    captionTerms.none { it.equals(stat.displayForm, ignoreCase = true) }
                ) {
                    captionTerms.add(stat.displayForm)
                }
            }
        val caption = captionTerms.joinToString(" ")

        val recentRare = snapshot.learned
            .asSequence()
            .filter { it.count == 1 && isRareOrProperForm(it.displayForm) }
            .sortedByDescending { it.lastUsedMs }
            .take(MAX_DESC_ENTRIES)
            .map { it.displayForm }
            .joinToString(" ")

        val description = listOf(fieldSnippet, recentRare)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        return VocabContextPayload(
            title = title,
            caption = caption,
            description = description
        )
    }

    internal fun compileBundle(
        saved: List<SavedVocabEntry>,
        autoCorrections: List<AutoCorrectionRule>,
        learned: List<LearnedWordStat> = emptyList()
    ): CompiledBundle {
        data class RawRule(
            val patternText: String,
            val replacement: String,
            val requiresContext: Boolean,
            val contextHints: Set<String>
        )

        val rawRules = ArrayList<RawRule>(saved.size * 2 + autoCorrections.size)
        val seenPatterns = HashSet<String>()

        // 1. Explicit user-saved rules always take highest precedence (unconditional)
        for (entry in saved) {
            val term = entry.term.trim()
            if (term.length < 2) continue

            val alias = entry.alias?.trim()
            if (!alias.isNullOrEmpty() && seenPatterns.add(alias.lowercase(Locale.ROOT))) {
                rawRules.add(RawRule(alias, term, requiresContext = false, contextHints = emptySet()))
            }
            if (seenPatterns.add(term.lowercase(Locale.ROOT))) {
                rawRules.add(RawRule(term, term, requiresContext = false, contextHints = emptySet()))
            }
        }

        // 2. Auto-learned error corrections (respecting context guard when requiresContext=true)
        for (rule in autoCorrections) {
            val wrong = rule.wrongPhrase.trim()
            val right = rule.rightPhrase.trim()
            if (wrong.length < 2 || right.length < 2) continue
            val key = wrong.lowercase(Locale.ROOT)
            if (!seenPatterns.add(key)) continue
            val needsCtx = rule.requiresContext && rule.hits < 2
            val hints = rule.contextHints.mapTo(HashSet()) { foldForComparison(it) }
            rawRules.add(
                RawRule(
                    patternText = wrong,
                    replacement = right,
                    requiresContext = needsCtx,
                    contextHints = hints
                )
            )
        }

        // Longest matches first so multi-word phrases & aliases win before shorter tokens
        rawRules.sortByDescending { it.patternText.length }

        val compiledRules = rawRules.map { rule ->
            val escaped = Regex.escape(rule.patternText).replace(Regex("\\\\ "), "\\\\s+")
            val regex = Regex(
                pattern = "(?<![\\p{L}\\p{N}_])$escaped(?![\\p{L}\\p{N}_])",
                option = RegexOption.IGNORE_CASE
            )
            val isExplicitCased = rule.replacement.any { it.isUpperCase() }
            CompiledRule(
                regex = regex,
                replacement = rule.replacement,
                preserveSentenceStartCase = !isExplicitCased,
                requiresContext = rule.requiresContext,
                contextHints = rule.contextHints
            )
        }

        // 3. Compound-split rescue table for single-word rare/brand terms (>= 5 chars, no spaces)
        // Automatically heals "fast api" -> "FastAPI", "git hub" -> "GitHub", "supa base" -> "Supabase"
        val compoundMap = HashMap<String, String>()
        for (entry in saved) {
            val t = entry.term.trim()
            if (!t.contains(' ') && t.length >= 5) {
                compoundMap[foldForComparison(t)] = t
            }
        }
        for (rule in autoCorrections) {
            val r = rule.rightPhrase.trim()
            if (!r.contains(' ') && r.length >= 5) {
                compoundMap.putIfAbsent(foldForComparison(r), r)
            }
        }
        for (stat in learned) {
            if (stat.count >= AUTO_LEARN_MIN_COUNT && !stat.displayForm.contains(' ') && stat.displayForm.length >= 6) {
                if (isRareOrProperForm(stat.displayForm)) {
                    compoundMap.putIfAbsent(foldForComparison(stat.displayForm), stat.displayForm)
                }
            }
        }

        return CompiledBundle(rules = compiledRules, compoundSplitMap = compoundMap)
    }

    fun applyPreferredSpelling(
        text: String,
        saved: List<SavedVocabEntry>,
        autoCorrections: List<AutoCorrectionRule> = emptyList(),
        learned: List<LearnedWordStat> = emptyList(),
        surroundingContext: String = ""
    ): String {
        if (text.isBlank()) return text
        if (saved.isEmpty() && autoCorrections.isEmpty() && learned.isEmpty()) return text
        return applyCompiledBundle(
            text = text,
            bundle = compileBundle(saved, autoCorrections, learned),
            surroundingContext = surroundingContext
        )
    }

    internal fun applyCompiledBundle(
        text: String,
        bundle: CompiledBundle,
        surroundingContext: String = ""
    ): String {
        if (text.isBlank()) return text
        var result = text

        // Pass 1: Exact compound-split rescue ("fast api" -> "FastAPI", "supa base" -> "Supabase")
        if (bundle.compoundSplitMap.isNotEmpty()) {
            result = applyCompoundSplitRescue(result, bundle.compoundSplitMap)
        }

        if (bundle.rules.isEmpty()) return result

        // Precompute folded context tokens once ONLY if any rule requires context verification
        var contextBag: Set<String>? = null
        val hasContextualRules = bundle.rules.any { it.requiresContext }
        if (hasContextualRules) {
            val combined = if (surroundingContext.isNotBlank()) "$surroundingContext $result" else result
            contextBag = WORD_TOKEN_REGEX.findAll(combined)
                .map { foldForComparison(it.value) }
                .filter { it.length >= 2 }
                .toHashSet()
        }

        // Pass 2: Saved rules & auto-learned contextual error corrections
        for (rule in bundle.rules) {
            if (rule.requiresContext) {
                val bag = contextBag ?: continue
                if (rule.contextHints.isEmpty() || rule.contextHints.none { it in bag }) {
                    continue
                }
            }
            result = rule.regex.replace(result) { match ->
                if (rule.preserveSentenceStartCase && match.value.firstOrNull()?.isUpperCase() == true) {
                    rule.replacement.replaceFirstChar { ch ->
                        if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                    }
                } else {
                    rule.replacement
                }
            }
        }
        return result
    }

    fun extractPreservedProperWords(
        saved: List<SavedVocabEntry>,
        autoCorrections: List<AutoCorrectionRule> = emptyList()
    ): Set<String> {
        if (saved.isEmpty() && autoCorrections.isEmpty()) return emptySet()
        val out = HashSet<String>(saved.size + autoCorrections.size)
        for (entry in saved) {
            val firstToken = entry.term.trim().substringBefore(' ')
            if (firstToken.firstOrNull()?.isUpperCase() == true) {
                out.add(firstToken)
            }
        }
        for (rule in autoCorrections) {
            if (!rule.requiresContext || rule.hits >= 2) {
                val firstToken = rule.rightPhrase.trim().substringBefore(' ')
                if (firstToken.firstOrNull()?.isUpperCase() == true) {
                    out.add(firstToken)
                }
            }
        }
        return out
    }

    /**
     * Fuses adjacent 2-word ASR splits whose concatenated folded form exactly equals a known
     * saved/learned brand or technical term (e.g., "fast api" -> "FastAPI", "git hub" -> "GitHub").
     */
    private fun applyCompoundSplitRescue(text: String, compoundMap: Map<String, String>): String {
        val matches = WORD_TOKEN_REGEX.findAll(text).toList()
        if (matches.size < 2) return text

        val sb = StringBuilder(text.length)
        var cursor = 0
        var i = 0
        while (i < matches.size) {
            if (i + 1 < matches.size) {
                val m1 = matches[i]
                val m2 = matches[i + 1]
                val between = text.substring(m1.range.last + 1, m2.range.first)
                if (between == " ") {
                    val joinedFolded = foldForComparison(m1.value) + foldForComparison(m2.value)
                    val replacement = compoundMap[joinedFolded]
                    if (replacement != null) {
                        sb.append(text, cursor, m1.range.first)
                        val isExplicitCased = replacement.any { it.isUpperCase() }
                        if (!isExplicitCased && m1.value.firstOrNull()?.isUpperCase() == true) {
                            sb.append(
                                replacement.replaceFirstChar { ch ->
                                    if (ch.isLowerCase()) ch.titlecase(Locale.getDefault()) else ch.toString()
                                }
                            )
                        } else {
                            sb.append(replacement)
                        }
                        cursor = m2.range.last + 1
                        i += 2
                        continue
                    }
                }
            }
            i++
        }
        if (cursor == 0) return text
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    private data class TokenHunk(
        val wrongTokens: List<String>,
        val rightTokens: List<String>,
        val wrongStartIndex: Int,
        val rightStartIndex: Int
    )

    private fun extractLocalizedHunks(
        origMid: List<String>,
        editMid: List<String>,
        origOffset: Int,
        editOffset: Int
    ): Pair<List<TokenHunk>, Int> {
        val n = origMid.size
        val m = editMid.size
        if (n > 28 || m > 28) return emptyList<TokenHunk>() to 0

        if (n == 1 && m == 1) {
            return listOf(TokenHunk(origMid, editMid, origOffset, editOffset)) to 0
        }

        // Find exact anchor tokens inside the middle span via LCS so multiple edits split cleanly
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (origMid[i] == editMid[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }

        val anchors = ArrayList<Pair<Int, Int>>()
        var i = 0
        var j = 0
        while (i < n && j < m) {
            if (origMid[i] == editMid[j]) {
                anchors.add(i to j)
                i++
                j++
            } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                i++
            } else {
                j++
            }
        }
        if (anchors.isEmpty()) {
            return if (n <= 3 && m <= 3) {
                listOf(TokenHunk(origMid, editMid, origOffset, editOffset)) to 0
            } else {
                emptyList<TokenHunk>() to 0
            }
        }

        val hunks = ArrayList<TokenHunk>()
        var prevI = 0
        var prevJ = 0
        for ((ai, aj) in anchors) {
            if (ai > prevI && aj > prevJ) {
                hunks.add(
                    TokenHunk(
                        wrongTokens = origMid.subList(prevI, ai),
                        rightTokens = editMid.subList(prevJ, aj),
                        wrongStartIndex = origOffset + prevI,
                        rightStartIndex = editOffset + prevJ
                    )
                )
            }
            prevI = ai + 1
            prevJ = aj + 1
        }
        if (n > prevI && m > prevJ) {
            hunks.add(
                TokenHunk(
                    wrongTokens = origMid.subList(prevI, n),
                    rightTokens = editMid.subList(prevJ, m),
                    wrongStartIndex = origOffset + prevI,
                    rightStartIndex = editOffset + prevJ
                )
            )
        }
        return hunks to anchors.size
    }

    private fun collectContextHints(
        allTokens: List<String>,
        hunkStart: Int,
        hunkEndExclusive: Int,
        fieldPrefixWords: List<String>
    ): List<String> {
        val hints = LinkedHashSet<String>()
        val leftRangeStart = (hunkStart - 3).coerceAtLeast(0)
        for (idx in (hunkStart - 1) downTo leftRangeStart) {
            val w = allTokens[idx]
            if (isContextHintToken(w)) hints.add(w.lowercase(Locale.ROOT))
        }
        val rightRangeEnd = (hunkEndExclusive + 3).coerceAtMost(allTokens.size)
        for (idx in hunkEndExclusive until rightRangeEnd) {
            val w = allTokens[idx]
            if (isContextHintToken(w)) hints.add(w.lowercase(Locale.ROOT))
        }
        if (hints.size < 2 && hunkStart <= 2 && fieldPrefixWords.isNotEmpty()) {
            val start = (fieldPrefixWords.size - 4).coerceAtLeast(0)
            for (idx in fieldPrefixWords.size - 1 downTo start) {
                val w = fieldPrefixWords[idx]
                if (isContextHintToken(w)) hints.add(w.lowercase(Locale.ROOT))
            }
        }
        return hints.take(4)
    }

    private fun isContextHintToken(word: String): Boolean {
        if (word.length < 3 || word.length > 28) return false
        val lower = word.lowercase(Locale.ROOT)
        if (lower in STOPWORDS) return false
        return word.count { it.isLetter() } >= 2
    }

    /**
     * Lightweight PT + EN phonetic/orthographic similarity in [0f, 1f].
     * Collapses spaces, accents, silent H, and PT/EN homophonic groups (`ph/f`, `k/qu/c`, `s/z/c`,
     * `sh/ch/x`, `y/i`, `w/v`, `au/o`, doubled letters) so real ASR mishearings score high while
     * semantic mind-changes score low.
     */
    internal fun phoneticSimilarity(a: String, b: String): Float {
        val fa = foldForComparison(a)
        val fb = foldForComparison(b)
        if (fa.isEmpty() || fb.isEmpty()) return 0f
        if (fa == fb) return 1f

        val rawSim = 1f - levenshtein(fa, fb).toFloat() / max(fa.length, fb.length).toFloat()

        val pa = phoneticKey(fa)
        val pb = phoneticKey(fb)
        val phonSim = if (pa.isNotEmpty() && pb.isNotEmpty()) {
            1f - levenshtein(pa, pb).toFloat() / max(pa.length, pb.length).toFloat()
        } else {
            rawSim
        }
        return max(rawSim, phonSim)
    }

    private fun foldForComparison(raw: String): String {
        val nfd = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        val stripped = COMBINING_MARKS_REGEX.replace(nfd, "")
        val sb = StringBuilder(stripped.length)
        for (c in stripped) {
            if (c.isLetterOrDigit()) sb.append(c)
        }
        return sb.toString()
    }

    private fun phoneticKey(folded: String): String {
        if (folded.isEmpty()) return ""
        var s = folded
            .replace("ph", "f")
            .replace("qu", "k")
            .replace("ck", "k")
            .replace("ch", "x")
            .replace("sh", "x")
            .replace("lh", "l")
            .replace("nh", "n")
            .replace("au", "o")
            .replace("ou", "o")
            .replace("ai", "e")
            .replace("ei", "e")
            .replace("th", "t")
            .replace("y", "i")
            .replace("w", "v")
            .replace("z", "s")
            .replace("j", "g")
            .replace("c", "k")
            .replace("h", "")
        // Trim trailing silent PT/EN vowel mismatch ("eman seque" -> "emansek" vs "emansec" -> "emansek")
        if (s.length >= 5 && s.endsWith("e")) {
            s = s.dropLast(1)
        }
        // Collapse consecutive repeated characters
        val sb = StringBuilder(s.length)
        var prev = '\u0000'
        for (ch in s) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                cur[j] = minOf(
                    cur[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    private fun sanitizeFieldContext(raw: String): String {
        if (raw.isBlank()) return ""
        val tail = raw.trim().takeLast(MAX_FIELD_CONTEXT_CHARS)
        return tail.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
    }

    private fun isLearnableToken(word: String): Boolean {
        if (word.isEmpty() || word.length > 32) return false
        val letterCount = word.count { it.isLetter() }
        if (letterCount < 2) return false
        val isAllUpperAcronym = word.length in 2..6 && word.all { !it.isLetter() || it.isUpperCase() }
        if (word.length < 4 && !isAllUpperAcronym) return false
        val lower = word.lowercase(Locale.ROOT)
        if (lower in STOPWORDS) return false
        return true
    }

    private fun isRareOrProperForm(word: String): Boolean {
        if (word.length >= 7) return true
        val hasInternalUpper = word.drop(1).any { it.isUpperCase() }
        val isAcronym = word.length in 2..6 && word.all { !it.isLetter() || it.isUpperCase() }
        return hasInternalUpper || isAcronym || word.firstOrNull()?.isUpperCase() == true
    }

    private fun chooseDisplayForm(
        existingDisplay: String?,
        observedWord: String,
        observedAtSentenceStart: Boolean
    ): String {
        val observedHasInternalUpper = observedWord.drop(1).any { it.isUpperCase() }
        val existingHasInternalUpper = existingDisplay != null && existingDisplay.drop(1).any { it.isUpperCase() }
        return when {
            observedHasInternalUpper -> observedWord
            existingHasInternalUpper -> existingDisplay!!
            !observedAtSentenceStart && observedWord.firstOrNull()?.isUpperCase() == true -> observedWord
            existingDisplay != null && existingDisplay.firstOrNull()?.isUpperCase() == true &&
                observedWord.firstOrNull()?.isLowerCase() == true -> existingDisplay
            observedAtSentenceStart && observedWord.firstOrNull()?.isUpperCase() == true ->
                existingDisplay ?: observedWord.lowercase(Locale.ROOT)
            else -> existingDisplay ?: observedWord
        }
    }
}

class PersonalLexiconRepository(context: Context) {
    private val lexiconFile = File(context.filesDir, "personal_lexicon.json")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val _snapshot = MutableStateFlow(loadFromDisk())
    val snapshot: StateFlow<LexiconSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var compiledBundle: PersonalLexiconLogic.CompiledBundle =
        PersonalLexiconLogic.compileBundle(
            _snapshot.value.saved,
            _snapshot.value.autoCorrections,
            _snapshot.value.learned
        )

    @Volatile
    private var preservedProperCache: Set<String> =
        PersonalLexiconLogic.extractPreservedProperWords(
            _snapshot.value.saved,
            _snapshot.value.autoCorrections
        )

    @Synchronized
    fun addFromUserInput(rawInput: String): SavedVocabEntry? {
        val parsed = PersonalLexiconLogic.parseUserInput(rawInput) ?: return null
        val updated = PersonalLexiconLogic.upsertSaved(
            current = _snapshot.value,
            term = parsed.term,
            alias = parsed.alias
        )
        commitSnapshot(updated)
        return updated.saved.firstOrNull()
    }

    @Synchronized
    fun addWord(term: String, alias: String? = null): SavedVocabEntry? {
        val clean = term.trim()
        if (clean.length < 2) return null
        val updated = PersonalLexiconLogic.upsertSaved(_snapshot.value, term = clean, alias = alias)
        commitSnapshot(updated)
        return updated.saved.firstOrNull()
    }

    @Synchronized
    fun removeSaved(entryId: String) {
        val updated = PersonalLexiconLogic.removeSaved(_snapshot.value, entryId)
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    @Synchronized
    fun promoteLearned(normalizedKey: String) {
        val updated = PersonalLexiconLogic.promoteLearnedToSaved(_snapshot.value, normalizedKey)
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    @Synchronized
    fun dismissLearned(normalizedKey: String) {
        val updated = PersonalLexiconLogic.dismissLearned(_snapshot.value, normalizedKey)
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    @Synchronized
    fun promoteAutoCorrection(ruleId: String) {
        val updated = PersonalLexiconLogic.promoteAutoCorrectionToSaved(_snapshot.value, ruleId)
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    @Synchronized
    fun dismissAutoCorrection(ruleId: String) {
        val updated = PersonalLexiconLogic.dismissAutoCorrection(_snapshot.value, ruleId)
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    fun learnFromTranscriptAsync(transcript: String, targetPackage: String? = null) {
        if (transcript.isBlank()) return
        ioScope.launch {
            synchronized(this@PersonalLexiconRepository) {
                val updated = PersonalLexiconLogic.learnFromTranscript(
                    current = _snapshot.value,
                    transcript = transcript,
                    targetPackage = targetPackage
                )
                if (updated !== _snapshot.value) {
                    commitSnapshot(updated)
                }
            }
        }
    }

    @Synchronized
    fun learnFromFieldEdit(
        dictatedText: String,
        editedText: String,
        fieldPrefixBefore: String = ""
    ) {
        if (dictatedText.isBlank() || editedText.isBlank() || dictatedText.trim() == editedText.trim()) return
        val updated = PersonalLexiconLogic.recordAutomaticCorrections(
            current = _snapshot.value,
            dictatedText = dictatedText,
            editedText = editedText,
            fieldPrefixBefore = fieldPrefixBefore
        )
        if (updated !== _snapshot.value) {
            commitSnapshot(updated)
        }
    }

    fun buildContextPayload(
        includeAutoLearned: Boolean,
        fieldContextText: String = "",
        targetPackage: String? = null
    ): VocabContextPayload =
        PersonalLexiconLogic.buildContextPayload(
            snapshot = _snapshot.value,
            includeAutoLearned = includeAutoLearned,
            fieldContextText = fieldContextText,
            targetPackage = targetPackage
        )

    fun applyPreferredSpelling(text: String, surroundingContext: String = ""): String =
        PersonalLexiconLogic.applyCompiledBundle(text, compiledBundle, surroundingContext)

    fun preservedProperWords(): Set<String> = preservedProperCache

    private fun commitSnapshot(updated: LexiconSnapshot) {
        compiledBundle = PersonalLexiconLogic.compileBundle(
            updated.saved,
            updated.autoCorrections,
            updated.learned
        )
        preservedProperCache = PersonalLexiconLogic.extractPreservedProperWords(
            updated.saved,
            updated.autoCorrections
        )
        _snapshot.value = updated
        persistAsync(updated)
    }

    private fun persistAsync(snap: LexiconSnapshot) {
        ioScope.launch {
            runCatching {
                val root = JSONObject()
                val savedArr = JSONArray()
                for (item in snap.saved) {
                    savedArr.put(
                        JSONObject().apply {
                            put("id", item.id)
                            put("term", item.term)
                            if (item.alias != null) put("alias", item.alias)
                            put("addedAtMs", item.addedAtMs)
                        }
                    )
                }
                val learnedArr = JSONArray()
                for (stat in snap.learned) {
                    learnedArr.put(
                        JSONObject().apply {
                            put("k", stat.normalizedKey)
                            put("d", stat.displayForm)
                            put("c", stat.count)
                            put("t", stat.lastUsedMs)
                        }
                    )
                }
                val autoArr = JSONArray()
                for (rule in snap.autoCorrections) {
                    autoArr.put(
                        JSONObject().apply {
                            put("id", rule.id)
                            put("w", rule.wrongPhrase)
                            put("r", rule.rightPhrase)
                            put("h", rule.hits)
                            put("s", rule.phoneticScore.toDouble())
                            put("rc", rule.requiresContext)
                            put("t", rule.lastUsedMs)
                            val ctxArr = JSONArray()
                            for (hint in rule.contextHints) ctxArr.put(hint)
                            put("ctx", ctxArr)
                        }
                    )
                }
                val appObj = JSONObject()
                for ((pkg, terms) in snap.appRecentTerms) {
                    val arr = JSONArray()
                    for (t in terms) arr.put(t)
                    appObj.put(pkg, arr)
                }
                val ignoredArr = JSONArray()
                for (key in snap.ignoredKeys) {
                    ignoredArr.put(key)
                }
                root.put("saved", savedArr)
                root.put("learned", learnedArr)
                root.put("auto", autoArr)
                root.put("apps", appObj)
                root.put("ignored", ignoredArr)

                val tmp = File(lexiconFile.parentFile, "personal_lexicon.json.tmp")
                tmp.writeText(root.toString())
                if (lexiconFile.exists()) lexiconFile.delete()
                tmp.renameTo(lexiconFile)
            }
        }
    }

    private fun loadFromDisk(): LexiconSnapshot {
        if (!lexiconFile.exists()) return LexiconSnapshot()
        return runCatching {
            val root = JSONObject(lexiconFile.readText())
            val savedArr = root.optJSONArray("saved") ?: JSONArray()
            val saved = ArrayList<SavedVocabEntry>(savedArr.length())
            for (i in 0 until savedArr.length()) {
                val o = savedArr.optJSONObject(i) ?: continue
                val term = o.optString("term", "").trim()
                if (term.length < 2) continue
                val alias = o.optString("alias", "").trim().takeIf { it.length >= 2 }
                saved.add(
                    SavedVocabEntry(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        term = term,
                        alias = alias,
                        addedAtMs = o.optLong("addedAtMs", System.currentTimeMillis())
                    )
                )
            }

            val learnedArr = root.optJSONArray("learned") ?: JSONArray()
            val learned = ArrayList<LearnedWordStat>(learnedArr.length())
            for (i in 0 until learnedArr.length()) {
                val o = learnedArr.optJSONObject(i) ?: continue
                val key = o.optString("k", "").trim()
                val disp = o.optString("d", "").trim()
                if (key.length < 2 || disp.length < 2) continue
                learned.add(
                    LearnedWordStat(
                        normalizedKey = key,
                        displayForm = disp,
                        count = o.optInt("c", 1).coerceAtLeast(1),
                        lastUsedMs = o.optLong("t", System.currentTimeMillis())
                    )
                )
            }

            val autoArr = root.optJSONArray("auto") ?: JSONArray()
            val auto = ArrayList<AutoCorrectionRule>(autoArr.length())
            for (i in 0 until autoArr.length()) {
                val o = autoArr.optJSONObject(i) ?: continue
                val wrong = o.optString("w", "").trim()
                val right = o.optString("r", "").trim()
                if (wrong.length < 2 || right.length < 2) continue
                val ctxArr = o.optJSONArray("ctx")
                val ctxHints = ArrayList<String>()
                if (ctxArr != null) {
                    for (j in 0 until ctxArr.length()) {
                        val h = ctxArr.optString(j, "").trim()
                        if (h.isNotEmpty()) ctxHints.add(h)
                    }
                }
                auto.add(
                    AutoCorrectionRule(
                        id = o.optString("id", UUID.randomUUID().toString()),
                        wrongPhrase = wrong,
                        rightPhrase = right,
                        contextHints = ctxHints,
                        hits = o.optInt("h", 1).coerceAtLeast(1),
                        phoneticScore = o.optDouble("s", 1.0).toFloat(),
                        requiresContext = o.optBoolean("rc", false),
                        lastUsedMs = o.optLong("t", System.currentTimeMillis())
                    )
                )
            }

            val appObj = root.optJSONObject("apps")
            val apps = LinkedHashMap<String, List<String>>()
            if (appObj != null) {
                val keys = appObj.keys()
                while (keys.hasNext()) {
                    val pkg = keys.next()
                    val arr = appObj.optJSONArray(pkg) ?: continue
                    val list = ArrayList<String>(arr.length())
                    for (j in 0 until arr.length()) {
                        val t = arr.optString(j, "").trim()
                        if (t.isNotEmpty()) list.add(t)
                    }
                    if (list.isNotEmpty()) apps[pkg] = list
                }
            }

            val ignoredArr = root.optJSONArray("ignored") ?: JSONArray()
            val ignored = HashSet<String>(ignoredArr.length())
            for (i in 0 until ignoredArr.length()) {
                val k = ignoredArr.optString(i, "").trim()
                if (k.isNotEmpty()) ignored.add(k)
            }

            LexiconSnapshot(
                saved = saved,
                learned = learned,
                autoCorrections = auto,
                appRecentTerms = apps,
                ignoredKeys = ignored
            )
        }.getOrDefault(LexiconSnapshot())
    }
}
