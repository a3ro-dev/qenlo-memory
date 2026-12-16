package dev.a3ro.qenlomemory.engine

/**
 * Two small text checks from store.py, unchanged: [redact] keeps keys and passwords out of the store, and
 * [contradicts] guesses, without any language model, that two notes about the same thing disagree.
 * Every pattern runs with unicode character classes, because python's \w, \d and \b are unicode-aware.
 */
object Checks {

    private const val SPACE = """\p{Z}\t-\r\u0085"""
    private const val WORD = """[\p{L}\p{N}_]"""
    private val whitespace = Regex("""[$SPACE]+""")

    private val SECRET = Regex(
        """(?<!$WORD)sk-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[\p{L}\p{N}_]{20,}|AKIA[0-9A-Z]{16}""" +
            """|xox[baprs]-[A-Za-z0-9-]{10,}|-----BEGIN [A-Z ]*PRIVATE KEY-----(?s:.*?)(?:-----END [A-Z ]*PRIVATE KEY-----|$)""" +
            """|((?i:(?<![a-z0-9])(?:password|passwd|pass|pwd|secret(?:_access)?_key|secret|api[_-]?key|token)(?!$WORD))["']?[$SPACE]*[:=][$SPACE]*["']?""" +
            """|(?i:(?<![a-z0-9])password[$SPACE]+(?:is|as|to)[$SPACE]+)["']?)[^$SPACE]{6,}"""
    )

    /** replaces anything that looks like a secret with [redacted], keeping the "password: " part in front. */
    fun redact(text: String): String = SECRET.replace(text) { m -> (m.groups[1]?.value ?: "") + "[redacted]" }

    private val NEG = Regex("""(?<!$WORD)(?:not|no|never|none|cannot|without|stop(?:ped)?|disabled?|removed?|deprecated|avoid|don't|doesn't|isn't|aren't|won't|can't|shouldn't|wasn't)(?!$WORD)|n't(?!$WORD)""", RegexOption.IGNORE_CASE)
    private val TOKEN = Regex("""[\p{L}\p{N}_.:#/-]+""")
    private val VALUE = Regex("""v?\p{Nd}+(?:[.:]\p{Nd}+)*[a-z%]{0,2}""") // 5433, 3.12, v1.0.0, 17:05, 30s, 8gb
    // words that name which thing ("step 3"), so two numbers after them don't disagree
    private val LABEL = "agent note step item issue pr ticket session part phase task test case line row id round run".split(" ").toSet()
    private const val SHORT = 30 // words. a long note holds many facts, so one "not" in it says little

    /** value tokens by the content word just before them: "listens on port 5433" -> {port: [5433]}. */
    fun slots(text: String): Map<String, Set<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        var anchor = ""
        for (m in TOKEN.findAll(text)) {
            val t = m.value.trim('.', ':', ',', ';')
            if (VALUE.matches(t)) {
                if (anchor.isNotEmpty() && anchor !in LABEL) out.getOrPut(anchor) { LinkedHashSet() }.add(t)
            } else if (t.isNotEmpty() && t.all { it.isLetter() } && t !in Fts.STOP) {
                anchor = t
            }
        }
        return out
    }

    private data class Shape(val v: Boolean, val dots: Int, val colons: Int, val unit: String)
    private fun shape(values: Set<String>) = values.map { v ->
        Shape(v[0] == 'v', v.count { it == '.' }, v.count { it == ':' }, v.trimStart { it.isDigit() || it in "v.:" })
    }.toSet()

    /** why the new text seems to disagree with the old one, or "". Only for pairs already known to be related. */
    fun contradicts(new: String, old: String): String {
        val a = new.lowercase(); val b = old.lowercase()
        val sa = slots(a); val sb = slots(b)
        // python iterates a set here; the order only matters when two words disagree at once
        for (word in sa.keys.filter { it in sb }) {
            val x = sa.getValue(word); val y = sb.getValue(word)
            if (x.none { it in y } && shape(x).any { it in shape(y) }) { // 192k vs 402 is a unit mismatch, not a change
                return "$word: ${y.sorted().joinToString(", ")} -> ${x.sorted().joinToString(", ")}"
            }
        }
        val words = maxOf(a.split(whitespace).count { it.isNotEmpty() }, b.split(whitespace).count { it.isNotEmpty() })
        if (words <= SHORT && NEG.containsMatchIn(a) != NEG.containsMatchIn(b)) return "one says not"
        return ""
    }
}
