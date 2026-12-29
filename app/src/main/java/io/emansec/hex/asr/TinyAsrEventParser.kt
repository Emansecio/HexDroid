package io.emansec.hex.asr

import org.json.JSONArray
import org.json.JSONObject

data class WordPiece(
    val text: String,
    val start: Double,
    val end: Double,
    val join: Boolean
)

class TinyAsrTranscriptAccumulator {
    private val committed = mutableListOf<WordPiece>()
    private val partial = mutableListOf<WordPiece>()
    var lastEouProbability: Double = 1.0
        private set

    fun reset() {
        committed.clear()
        partial.clear()
        lastEouProbability = 1.0
    }

    /** Returns true if committed or partial transcript words changed. */
    fun applyEventsJson(json: String): Boolean {
        val trimmed = json.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return false
        var changed = false
        val array = JSONArray(trimmed)
        for (i in 0 until array.length()) {
            val ev = array.optJSONObject(i) ?: continue
            when (ev.optString("type")) {
                "commit" -> {
                    val wordsArr = ev.optJSONArray("words")
                    if (wordsArr != null) {
                        committed.addAll(parseWords(wordsArr))
                    }
                    partial.clear()
                    changed = true
                }
                "replace" -> {
                    committed.clear()
                    val wordsArr = ev.optJSONArray("words")
                    if (wordsArr != null) {
                        committed.addAll(parseWords(wordsArr))
                    }
                    partial.clear()
                    changed = true
                }
                "partial" -> {
                    partial.clear()
                    ev.optJSONArray("open")?.let { partial.addAll(parseWords(it)) }
                    ev.optJSONArray("tail")?.let { partial.addAll(parseWords(it)) }
                    changed = true
                }
                "eou" -> {
                    lastEouProbability = ev.optDouble("p", 1.0)
                }
            }
        }
        return changed
    }

    fun buildLivePreview(): String {
        if (committed.isEmpty() && partial.isEmpty()) return ""
        val combined = ArrayList<WordPiece>(committed.size + partial.size)
        combined.addAll(committed)
        combined.addAll(partial)
        return joinWordPieces(combined, cleanTrailingCutoff = false)
    }

    fun buildFinalText(cleanTrailingCutoff: Boolean = true): String {
        val source = if (committed.isNotEmpty()) committed else partial
        return joinWordPieces(source, cleanTrailingCutoff = cleanTrailingCutoff)
    }

    private fun parseWords(arr: JSONArray): List<WordPiece> {
        val out = ArrayList<WordPiece>(arr.length())
        for (i in 0 until arr.length()) {
            val obj: JSONObject = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text", "")
            if (text.isEmpty()) continue
            out.add(
                WordPiece(
                    text = text,
                    start = obj.optDouble("start", 0.0),
                    end = obj.optDouble("end", 0.0),
                    join = obj.optBoolean("join", false)
                )
            )
        }
        return out
    }

    companion object {
        fun joinWordPieces(words: List<WordPiece>, cleanTrailingCutoff: Boolean): String {
            if (words.isEmpty()) return ""
            val sb = StringBuilder()
            for (word in words) {
                val piece = word.text
                if (piece.isEmpty()) continue
                val needsSpace = sb.isNotEmpty() &&
                    !word.join &&
                    !piece.startsWith("\n") &&
                    !sb.endsWith(" ") &&
                    !sb.endsWith("\n")
                if (needsSpace) {
                    sb.append(' ')
                }
                sb.append(piece)
            }
            var result = sb.toString().trim()
            if (cleanTrailingCutoff && result.endsWith("...") && !result.endsWith("....")) {
                val withoutDots = result.removeSuffix("...").trimEnd()
                if (withoutDots.isNotEmpty()) {
                    result = withoutDots
                }
            }
            return result
        }
    }
}
