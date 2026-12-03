package com.bydassistantng.wake

import java.util.Locale

/**
 * Turns a wake word into the pieces the detector's model was trained on, and writes the detector's keyword list.
 *
 * The model (a small English Zipformer from the sherpa-onnx project) does not know words: it knows 500 pieces of words
 * ("▁HE", "LL", "O"...), chosen by a SentencePiece unigram model. A word must be cut into pieces exactly the way that
 * model cuts it, or the detector listens for a sequence it was never trained to hear. This is that cut: the split of the
 * text into known pieces with the highest total score (Viterbi), which is what SentencePiece does for a unigram model.
 * It was checked against SentencePiece itself on 20,000 strings with no difference; the pieces and their scores are in
 * the asset `wakeword/pieces.tsv`, taken from the model's own file.
 */
class WakeTokenizer(pieceLines: Sequence<String>) {
    private val scores = HashMap<String, Float>()
    private val longest: Int

    init {
        for (line in pieceLines) {
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) continue
            val piece = line.substring(0, tab)
            // <blk>, <sos/eos> and <unk> are the model's own marks, never part of a word.
            if (piece.startsWith("<") && piece.endsWith(">")) continue
            scores[piece] = line.substring(tab + 1).trim().toFloatOrNull() ?: continue
        }
        longest = scores.keys.maxOfOrNull { it.length } ?: 0
    }

    val isUsable: Boolean get() = scores.isNotEmpty()

    /** The pieces of [phrase] (already normalised, see [WakePhrases.normalize]), or null when a letter has no piece. */
    fun encode(phrase: String): List<String>? {
        val words = phrase.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val text = words.joinToString("") { WORD_START + it }
        val n = text.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (start in 0 until n) {
            if (best[start] == Float.NEGATIVE_INFINITY) continue
            val maxEnd = minOf(n, start + longest)
            for (end in start + 1..maxEnd) {
                val score = scores[text.substring(start, end)] ?: continue
                val total = best[start] + score
                if (total > best[end]) {
                    best[end] = total
                    from[end] = start
                }
            }
        }
        if (from[n] < 0) return null
        val pieces = ArrayList<String>()
        var end = n
        while (end > 0) {
            val start = from[end]
            pieces += text.substring(start, end)
            end = start
        }
        pieces.reverse()
        return pieces
    }

    /** One line of the detector's keyword list: the pieces, the bonus, the bar to clear, and the name it is reported by. */
    fun keywordLine(phrase: String, boost: Float, threshold: Float): String? {
        val pieces = encode(phrase) ?: return null
        return String.format(Locale.ROOT, "%s :%.2f #%.2f @%s", pieces.joinToString(" "), boost, threshold, phrase.replace(' ', '_'))
    }

    /** The whole keyword list for these spellings at this sensitivity; spellings the model cannot spell are left out. */
    fun keywordsFile(phrases: List<String>, sensitivity: Int): String =
        phrases.mapNotNull { keywordLine(it, WakeSensitivity.boost(sensitivity), WakeSensitivity.threshold(sensitivity)) }
            .joinToString("") { it + "\n" }

    companion object {
        /** SentencePiece's mark for the start of a word. */
        const val WORD_START = "▁"

        /** The name the detector reports ("HEY_SOFIA") back as the phrase ("HEY SOFIA"). */
        fun phraseOf(reported: String): String = reported.replace('_', ' ').trim()
    }
}
