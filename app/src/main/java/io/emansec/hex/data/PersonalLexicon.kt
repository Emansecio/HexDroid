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
import java.util.Locale
import java.util.UUID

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
    val ignoredKeys: Set<String> = emptySet()
)

/**
 * Pure, offline personal vocabulary engine supporting:
 * 1) User-saved words, multi-word phrases, and phonetic alias corrections (`alias = Preferred`).
 * 2) Automatic passive learning of frequently spoken non-trivial words.
 * 3) Prioritized context payload generation for TinyASR's native Aho-Corasick BPE shallow fusion.
 * 4) Word-boundary-safe preferred spelling and casing normalization.
 */
object PersonalLexiconLogic {

    private const val MAX_SAVED_ENTRIES = 160
    private const val MAX_LEARNED_STATS = 160
    private const val MAX_TITLE_ENTRIES = 24
    private const val MAX_CAPTION_ENTRIES = 24
    private const val MAX_DESC_ENTRIES = 12
    const val AUTO_LEARN_MIN_COUNT = 2

    private val WORD_TOKEN_REGEX = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\-]*")

    // High-frequency PT + EN function/filler words skipped by passive auto-learning
    private val STOPWORDS = setOf(
        // Portuguese common function words & conversational fillers
        "para", "como", "mais", "muito", "muita", "muitos", "muitas", "você", "voces", "vocês",
        "isso", "isto", "esse", "essa", "esses", "essas", "este", "esta", "estes", "estas",
        "aqui", "agora", "também", "tambem", "depois", "antes", "quando", "porque", "porquê",
        "então", "entao", "sobre", "estou", "está", "esta", "estao", "estão", "estava", "estavam",
        "tenho", "temos", "tinha", "pode", "podem", "posso", "podia", "fazer", "fazendo", "feito",
        "coisa", "coisas", "gente", "tudo", "nada", "hoje", "ontem", "amanhã", "amanha",
        "obrigado", "obrigada", "beleza", "valeu", "certo", "certeza", "verdade", "sempre",
        "nunca", "ainda", "melhor", "pior", "maior", "menor", "outro", "outra", "outros", "outras",
        "mesmo", "mesma", "mesmos", "mesmas", "todos", "todas", "cada", "qual", "quais", "onde",
        "quem", "assim", "entre", "pelo", "pela", "pelos", "pelas", "nessa", "nesse", "nesta",
        "neste", "dessa", "desse", "desta", "deste", "numa", "numas", "fala", "falar", "falando",
        "disse", "dizer", "olha", "olhar", "acho", "achar", "parece", "sabe", "saber", "quero",
        "queria", "preciso", "precisa", "vamos", "foram", "seria", "fiquei", "ficou", "ficar",
        "deixa", "deixar", "colocar", "mandar", "mandei", "passar", "passei", "chegar", "chegou",
        "voltar", "voltou", "tempo", "hora", "horas", "dias", "semana", "parte", "lado", "caso",
        "jeito", "forma", "tipo", "pois", "entendi", "tranquilo", "perfeito", "legal", "show",
        "cara", "pessoal", "galera", "tarde", "noite", "manha", "manhã", "favor", "manda",
        "mande", "ver", "aqui", "onde", "qualquer", "algum", "alguma", "alguns", "algumas",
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
        val preserveSentenceStartCase: Boolean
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
        // Remove pinned term from auto-learned + ignored lists so UI stays clean and deduplicated
        val nextLearned = current.learned.filterNot { it.normalizedKey == normTerm }
        val nextIgnored = current.ignoredKeys - normTerm
        return current.copy(saved = nextSaved, learned = nextLearned, ignoredKeys = nextIgnored)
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

    /**
     * Extracts learnable non-trivial words from a completed transcript and increments frequency.
     * Words used >= [AUTO_LEARN_MIN_COUNT] times automatically enter TinyASR's `caption` tier.
     */
    fun learnFromTranscript(
        current: LexiconSnapshot,
        transcript: String,
        nowMs: Long = System.currentTimeMillis()
    ): LexiconSnapshot {
        if (transcript.isBlank()) return current

        val savedKeys = current.saved.map { it.term.lowercase(Locale.ROOT) }.toSet()
        val statsByKey = current.learned.associateBy { it.normalizedKey }.toMutableMap()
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
            if (key in savedKeys || key in current.ignoredKeys) continue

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

        if (!changed) return current

        val pruned = statsByKey.values
            .sortedWith(
                compareByDescending<LearnedWordStat> { it.count >= AUTO_LEARN_MIN_COUNT }
                    .thenByDescending { it.count }
                    .thenByDescending { it.lastUsedMs }
            )
            .take(MAX_LEARNED_STATS)

        return current.copy(learned = pruned)
    }

    /**
     * Extracts clean unique candidate words from a dictation entry so the user can save any word
     * in 1 tap from the Histórico tab.
     */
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
     * - `title` (2.0x): user-saved words & phrases separated by `" | "` (prevents fake cross-entry bigrams
     *   while keeping genuine multi-word phrases like "Claude Code" intact!).
     * - `caption` (1.3x): auto-learned frequent words (`count >= 2`).
     * - `description` (1.0x): recent long/CamelCase/acronym single-mention words so a new term stays warm.
     */
    fun buildContextPayload(
        snapshot: LexiconSnapshot,
        includeAutoLearned: Boolean = true
    ): VocabContextPayload {
        val title = snapshot.saved
            .asSequence()
            .map { it.term.trim() }
            .filter { it.length >= 2 }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_TITLE_ENTRIES)
            .joinToString(" | ")

        if (!includeAutoLearned) {
            return VocabContextPayload(title = title)
        }

        val frequent = snapshot.learned
            .asSequence()
            .filter { it.count >= AUTO_LEARN_MIN_COUNT }
            .sortedWith(
                compareByDescending<LearnedWordStat> { it.count }
                    .thenByDescending { it.lastUsedMs }
            )
            .take(MAX_CAPTION_ENTRIES)
            .map { it.displayForm }
            .joinToString(" ")

        val recentRare = snapshot.learned
            .asSequence()
            .filter { it.count == 1 && isRareOrProperForm(it.displayForm) }
            .sortedByDescending { it.lastUsedMs }
            .take(MAX_DESC_ENTRIES)
            .map { it.displayForm }
            .joinToString(" ")

        return VocabContextPayload(
            title = title,
            caption = frequent,
            description = recentRare
        )
    }

    internal fun compileRules(saved: List<SavedVocabEntry>): List<CompiledRule> {
        if (saved.isEmpty()) return emptyList()

        data class RawRule(val patternText: String, val replacement: String)

        val rawRules = ArrayList<RawRule>(saved.size * 2)
        val seenPatterns = HashSet<String>()

        for (entry in saved) {
            val term = entry.term.trim()
            if (term.length < 2) continue

            val alias = entry.alias?.trim()
            if (!alias.isNullOrEmpty() && seenPatterns.add(alias.lowercase(Locale.ROOT))) {
                rawRules.add(RawRule(alias, term))
            }
            if (seenPatterns.add(term.lowercase(Locale.ROOT))) {
                rawRules.add(RawRule(term, term))
            }
        }

        // Longest matches first so multi-word phrases & aliases win before shorter tokens
        rawRules.sortByDescending { it.patternText.length }

        return rawRules.map { rule ->
            val escaped = Regex.escape(rule.patternText).replace(Regex("\\\\ "), "\\\\s+")
            val regex = Regex(
                pattern = "(?<![\\p{L}\\p{N}_])$escaped(?![\\p{L}\\p{N}_])",
                option = RegexOption.IGNORE_CASE
            )
            // If user saved a purely lowercase term (e.g. "hex"), preserve uppercase when matched at sentence start.
            // If user saved explicit casing ("Supabase", "FastAPI", "iFood", "ADB"), enforce exact saved casing.
            val isExplicitCased = rule.replacement.any { it.isUpperCase() }
            CompiledRule(
                regex = regex,
                replacement = rule.replacement,
                preserveSentenceStartCase = !isExplicitCased
            )
        }
    }

    fun applyPreferredSpelling(text: String, saved: List<SavedVocabEntry>): String {
        if (text.isBlank() || saved.isEmpty()) return text
        return applyCompiledRules(text, compileRules(saved))
    }

    internal fun applyCompiledRules(text: String, rules: List<CompiledRule>): String {
        if (text.isBlank() || rules.isEmpty()) return text
        var result = text
        for (rule in rules) {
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

    fun extractPreservedProperWords(saved: List<SavedVocabEntry>): Set<String> {
        if (saved.isEmpty()) return emptySet()
        val out = HashSet<String>(saved.size)
        for (entry in saved) {
            val firstToken = entry.term.trim().substringBefore(' ')
            if (firstToken.firstOrNull()?.isUpperCase() == true) {
                out.add(firstToken)
            }
        }
        return out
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
    private var compiledRules: List<PersonalLexiconLogic.CompiledRule> =
        PersonalLexiconLogic.compileRules(_snapshot.value.saved)

    @Volatile
    private var preservedProperCache: Set<String> =
        PersonalLexiconLogic.extractPreservedProperWords(_snapshot.value.saved)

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

    fun learnFromTranscriptAsync(transcript: String) {
        if (transcript.isBlank()) return
        ioScope.launch {
            synchronized(this@PersonalLexiconRepository) {
                val updated = PersonalLexiconLogic.learnFromTranscript(_snapshot.value, transcript)
                if (updated !== _snapshot.value) {
                    commitSnapshot(updated)
                }
            }
        }
    }

    fun buildContextPayload(includeAutoLearned: Boolean): VocabContextPayload =
        PersonalLexiconLogic.buildContextPayload(_snapshot.value, includeAutoLearned)

    fun applyPreferredSpelling(text: String): String =
        PersonalLexiconLogic.applyCompiledRules(text, compiledRules)

    fun preservedProperWords(): Set<String> = preservedProperCache

    private fun commitSnapshot(updated: LexiconSnapshot) {
        compiledRules = PersonalLexiconLogic.compileRules(updated.saved)
        preservedProperCache = PersonalLexiconLogic.extractPreservedProperWords(updated.saved)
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
                val ignoredArr = JSONArray()
                for (key in snap.ignoredKeys) {
                    ignoredArr.put(key)
                }
                root.put("saved", savedArr)
                root.put("learned", learnedArr)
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

            val ignoredArr = root.optJSONArray("ignored") ?: JSONArray()
            val ignored = HashSet<String>(ignoredArr.length())
            for (i in 0 until ignoredArr.length()) {
                val k = ignoredArr.optString(i, "").trim()
                if (k.isNotEmpty()) ignored.add(k)
            }

            LexiconSnapshot(saved = saved, learned = learned, ignoredKeys = ignored)
        }.getOrDefault(LexiconSnapshot())
    }
}
