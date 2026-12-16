package dev.a3ro.qenlomemory.engine

import java.text.Normalizer

/**
 * The BERT tokenizer bge-small-en-v1.5 was trained with (uncased WordPiece over vocab.txt), written out so the
 * phone needs no tokenizer library. It follows huggingface tokenizers' BertNormalizer, BertPreTokenizer and
 * WordPiece; WordPieceParityTest compares its ids with the real tokenizer.json on conversation text.
 */
class WordPiece(vocabLines: List<String>, private val maxTokens: Int = 512) {
    private val vocab: Map<String, Int> = vocabLines.withIndex().associate { (i, w) -> w to i }
    private val unk = id("[UNK]")
    private val cls = id("[CLS]")
    private val sep = id("[SEP]")

    private fun id(token: String) = vocab[token] ?: error("vocab.txt has no $token")

    /** token ids with [CLS] in front and [SEP] at the end, cut to maxTokens. */
    fun encode(text: String): IntArray {
        val ids = ArrayList<Int>()
        ids.add(cls)
        loop@ for (word in preTokenize(normalize(text))) {
            for (piece in pieces(word)) {
                if (ids.size == maxTokens - 1) break@loop
                ids.add(piece)
            }
        }
        ids.add(sep)
        return ids.toIntArray()
    }

    // ---- BertNormalizer(clean_text, handle_chinese_chars, strip_accents = lowercase, lowercase) ----
    internal fun normalize(text: String): String {
        val clean = StringBuilder(text.length)
        text.codePoints().forEach { c ->
            when {
                c == 0 || c == 0xFFFD || isControl(c) -> {}
                isWhitespace(c) -> clean.append(' ')
                isCjk(c) -> clean.append(' ').appendCodePoint(c).append(' ')
                else -> clean.appendCodePoint(c)
            }
        }
        val stripped = StringBuilder()
        Normalizer.normalize(clean, Normalizer.Form.NFD).codePoints().forEach { c ->
            if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) stripped.appendCodePoint(c)
        }
        return stripped.toString().lowercase()
    }

    // ---- BertPreTokenizer: split on whitespace, and every punctuation character is a word by itself ----
    internal fun preTokenize(text: String): List<String> {
        val out = ArrayList<String>()
        val word = StringBuilder()
        fun flush() { if (word.isNotEmpty()) { out.add(word.toString()); word.setLength(0) } }
        text.codePoints().forEach { c ->
            when {
                isWhitespace(c) -> flush()
                isPunctuation(c) -> { flush(); out.add(String(Character.toChars(c))) }
                else -> word.appendCodePoint(c)
            }
        }
        flush()
        return out
    }

    // ---- WordPiece: longest match first, continuations prefixed ##, a word over 100 characters is [UNK] ----
    private fun pieces(word: String): List<Int> {
        if (word.codePointCount(0, word.length) > 100) return listOf(unk)
        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var found = -1
            while (end > start) {
                val sub = (if (start > 0) "##" else "") + word.substring(start, end)
                val hit = vocab[sub]
                if (hit != null) { found = hit; break }
                end = word.offsetByCodePoints(end, -1)
            }
            if (found < 0) return listOf(unk)
            out.add(found)
            start = end
        }
        return out
    }

    private fun isWhitespace(c: Int) = c == '\t'.code || c == '\n'.code || c == '\r'.code || c == ' '.code ||
        Character.isWhitespace(c) || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()

    private fun isControl(c: Int): Boolean {
        if (c == '\t'.code || c == '\n'.code || c == '\r'.code) return false
        return when (Character.getType(c)) {
            Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
            Character.PRIVATE_USE.toInt(), Character.UNASSIGNED.toInt() -> true
            else -> false
        }
    }

    private fun isPunctuation(c: Int): Boolean {
        if (c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126) return true
        return when (Character.getType(c)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(), Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }
    }

    private fun isCjk(c: Int) = c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF || c in 0x20000..0x2A6DF ||
        c in 0x2A700..0x2B73F || c in 0x2B740..0x2B81F || c in 0x2B820..0x2CEAF || c in 0xF900..0xFAFF ||
        c in 0x2F800..0x2FA1F
}
