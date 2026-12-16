package dev.a3ro.qenlomemory.engine

import java.text.Normalizer

/**
 * The keyword half of recall, written to behave like the sqlite FTS5 table qenlo-memory uses on the desktop:
 * `fts5(text, tokenize='porter unicode61')` queried with `bm25()`. Android's built-in sqlite has no FTS5, so the
 * phone can't just run the same SQL. Everything here mirrors one piece of sqlite's C code, and
 * FtsParityTest checks the tokens, stems and scores against python's sqlite3 on real conversation text.
 */
object Fts {
    /** sqlite's unicode61 tokenizer: runs of letters, digits and private-use characters, case folded, with
     * diacritics removed. sqlite folds with its own table; NFD + dropping combining marks gives the same result
     * for precomposed latin text, which is what the parity test covers. */
    fun unicode61(text: String): List<String> {
        val out = ArrayList<String>()
        val token = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isTokenChar(cp)) {
                token.appendCodePoint(fold(cp))
            } else if (token.isNotEmpty()) {
                out.add(token.toString())
                token.setLength(0)
            }
            i += Character.charCount(cp)
        }
        if (token.isNotEmpty()) out.add(token.toString())
        return out
    }

    private fun isTokenChar(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
        Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(),
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt(),
        Character.PRIVATE_USE.toInt() -> true
        else -> false
    }

    private fun fold(cp: Int): Int {
        val lower = Character.toLowerCase(cp)
        if (lower < 0x80) return lower
        val base = Normalizer.normalize(String(Character.toChars(lower)), Normalizer.Form.NFD)
        val first = base.codePointAt(0)
        // only strip when what's left is one plain character, as sqlite's remove_diacritics=1 does
        return if (base.codePointCount(0, base.length) > 1 && Character.getType(base.codePointAt(Character.charCount(first))) ==
            Character.NON_SPACING_MARK.toInt()) first else lower
    }

    /** the tokens FTS5 indexes for a text: unicode61, then the porter stemmer on each token. */
    fun tokens(text: String): List<String> = unicode61(text).map { Porter.stem(it) }

    // ---- the query side: qenlo_memory.store.fts_query ----

    // Python word characters are Unicode letters, numbers and underscore.
    private const val WORD_CHARS = """\p{L}\p{N}_"""
    private val WORD = Regex("""[$WORD_CHARS](?:[$WORD_CHARS./-]*[$WORD_CHARS])?""")
    val STOP: Set<String> = ("a an the and or but if of to in on at by for with from as is are was were be been being do does did " +
        "i me my you your he she it its we our they them their what which who whom when where why how this that " +
        "these those there here have has had not no can could would should will shall may might must so than then " +
        "about into over after before up down out just also very any some all").split(" ").toSet()

    /** the phrases `"w1" OR "w2" ...` that store.fts_query builds: each distinct non-stop word, which FTS5 then
     * tokenizes into a phrase ("staging.db.port" becomes the phrase staging db port). */
    fun queryPhrases(text: String): List<List<String>> {
        val words = LinkedHashSet<String>()
        for (m in WORD.findAll(text)) words.add(m.value.lowercase())
        return words.filter { it !in STOP }.map { tokens(it.replace("\"", "")) }.filter { it.isNotEmpty() }
    }
}

/**
 * Martin Porter's 1980 stemmer, in the form sqlite's fts5 porter tokenizer implements it (fts5_tokenize.c):
 * tokens shorter than 3 or longer than 64 bytes pass through unchanged.
 */
object Porter {
    private const val MAX_TOKEN = 64

    fun stem(token: String): String {
        val bytes = token.toByteArray(Charsets.UTF_8).size
        if (bytes < 3 || bytes > MAX_TOKEN) return token
        val b = StringBuilder(token)
        step1a(b)
        if (step1b(b)) step1b2(b)
        if (b.endsWith('y') && hasVowel(b, b.length - 1)) b.setCharAt(b.length - 1, 'i')
        step2(b)
        step3(b)
        step4(b)
        step5(b)
        return b.toString()
    }

    private fun isVowel(b: CharSequence, i: Int): Boolean = when (b[i]) {
        'a', 'e', 'i', 'o', 'u' -> true
        'y' -> i > 0 && !isVowel(b, i - 1)
        else -> false
    }

    private fun isConsonant(b: CharSequence, i: Int) = !isVowel(b, i)

    /** m, the number of VC sequences in b[0, n). */
    private fun measure(b: CharSequence, n: Int): Int {
        var m = 0
        var i = 0
        while (i < n && isConsonant(b, i)) i++
        while (i < n) {
            while (i < n && isVowel(b, i)) i++
            if (i >= n) break
            while (i < n && isConsonant(b, i)) i++
            m++
        }
        return m
    }

    private fun hasVowel(b: CharSequence, n: Int): Boolean = (0 until n).any { isVowel(b, it) }

    private fun endsDoubleConsonant(b: CharSequence, n: Int) = n >= 2 && b[n - 1] == b[n - 2] && isConsonant(b, n - 1)

    /** *o: stem ends cvc, where the last c is not w, x or y. */
    private fun cvc(b: CharSequence, n: Int): Boolean {
        if (n < 3 || !isConsonant(b, n - 3) || !isVowel(b, n - 2) || !isConsonant(b, n - 1)) return false
        val c = b[n - 1]
        return c != 'w' && c != 'x' && c != 'y'
    }

    private fun replaceIf(b: StringBuilder, suffix: String, with: String, minMeasure: Int): Boolean {
        if (!b.endsWith(suffix)) return false
        val stem = b.length - suffix.length
        if (measure(b, stem) > minMeasure) {
            b.setLength(stem)
            b.append(with)
        }
        return true // the suffix matched, so no other rule in this step applies
    }

    private fun step1a(b: StringBuilder) {
        when {
            b.endsWith("sses") -> b.setLength(b.length - 2)
            b.endsWith("ies") -> b.setLength(b.length - 2)
            b.endsWith("ss") -> {}
            b.endsWith("s") -> b.setLength(b.length - 1)
        }
    }

    /** returns true when ed or ing was removed, so step 1b's second part runs. */
    private fun step1b(b: StringBuilder): Boolean {
        if (b.endsWith("eed")) {
            if (measure(b, b.length - 3) > 0) b.setLength(b.length - 1)
            return false
        }
        for (suffix in arrayOf("ed", "ing")) {
            if (b.endsWith(suffix) && hasVowel(b, b.length - suffix.length)) {
                b.setLength(b.length - suffix.length)
                return true
            }
        }
        return false
    }

    private fun step1b2(b: StringBuilder) {
        if (b.endsWith("at") || b.endsWith("bl") || b.endsWith("iz")) {
            b.append('e')
        } else if (endsDoubleConsonant(b, b.length) && b.last() !in "lsz") {
            b.setLength(b.length - 1)
        } else if (measure(b, b.length) == 1 && cvc(b, b.length)) {
            b.append('e')
        }
    }

    private val STEP2 = arrayOf(
        "ational" to "ate", "tional" to "tion", "enci" to "ence", "anci" to "ance", "izer" to "ize", "bli" to "ble",
        "alli" to "al", "entli" to "ent", "eli" to "e", "ousli" to "ous", "ization" to "ize", "ation" to "ate",
        "ator" to "ate", "alism" to "al", "iveness" to "ive", "fulness" to "ful", "ousness" to "ous", "aliti" to "al",
        "iviti" to "ive", "biliti" to "ble", "logi" to "log",
    )
    private val STEP3 = arrayOf(
        "icate" to "ic", "ative" to "", "alize" to "al", "iciti" to "ic", "ical" to "ic", "ful" to "", "ness" to "",
    )
    private val STEP4 = arrayOf(
        "al", "ance", "ence", "er", "ic", "able", "ible", "ant", "ement", "ment", "ent", "ion", "ou", "ism", "ate",
        "iti", "ous", "ive", "ize",
    )

    private fun longestFirst(b: StringBuilder, rules: Array<Pair<String, String>>, minMeasure: Int) {
        for ((suffix, with) in rules.sortedByDescending { it.first.length }) {
            if (replaceIf(b, suffix, with, minMeasure)) return
        }
    }

    private fun step2(b: StringBuilder) = longestFirst(b, STEP2, 0)
    private fun step3(b: StringBuilder) = longestFirst(b, STEP3, 0)

    private fun step4(b: StringBuilder) {
        for (suffix in STEP4.sortedByDescending { it.length }) {
            if (!b.endsWith(suffix)) continue
            val stem = b.length - suffix.length
            val ok = measure(b, stem) > 1 && (suffix != "ion" || (stem > 0 && b[stem - 1] in "st"))
            if (ok) b.setLength(stem)
            return
        }
    }

    private fun step5(b: StringBuilder) {
        if (b.endsWith('e')) {
            val m = measure(b, b.length - 1)
            if (m > 1 || (m == 1 && !cvc(b, b.length - 1))) b.setLength(b.length - 1)
        }
        if (b.endsWith('l') && endsDoubleConsonant(b, b.length) && measure(b, b.length) > 1) b.setLength(b.length - 1)
    }
}
