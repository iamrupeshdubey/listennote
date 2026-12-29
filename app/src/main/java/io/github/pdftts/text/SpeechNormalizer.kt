package io.github.pdftts.text

/**
 * Rewrites displayed text into text that sounds right when spoken.
 *
 * The phonemizer (espeak-ng) already handles numbers, dates, most symbols and
 * common words. This layer fixes PDF-specific things espeak gets wrong or that
 * are unpleasant to hear: URLs, citation markers like "[12]", abbreviations
 * espeak would treat as sentence ends ("Dr." → pause after "Doctor"), bullets.
 *
 * The original text is kept for display; only the TTS input is normalized.
 */
object SpeechNormalizer {

    private val url = Regex("""\b(?:https?://|www\.)\S+""", RegexOption.IGNORE_CASE)
    private val email = Regex("""\b[\w.+-]+@[\w-]+\.[\w.-]+\b""")
    private val citation = Regex("""\s*\[\s*\d+(?:\s*[,–—-]\s*\d+)*\s*]""")
    private val bullets = Regex("""[•▪●◦‣∙■□➢►]""")
    private val dashBetweenWords = Regex("""\s+[–—]\s+|(?<=\w)—(?=\w)""")
    private val numericRange = Regex("""(\d)\s*[–—]\s*(\d)""")
    private val hyphenUnitRange = Regex(
        """(\d+)\s*-\s*(\d+)(?=\s+(?:degrees?|percent|%|million|billion|trillion|thousand|lakhs?|crores?|tonnes?|tons?|bps|points?|years?|months?|weeks?|days?|hours?|minutes?|mins?|seconds?|secs?|GW|MW|kW|GB|MB|KB|TB|km|cm|mm|m|kg|g|ml|l|times|people|items|steps|words|pages|sentences|USD|INR|Rs\.?)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val spaces = Regex("""\s+""")
    private val spaceBeforePunctuation = Regex("""\s+([,.;:!?])""")

    /** (pattern, replacement) pairs; patterns are word-boundary anchored and case-sensitive. */
    private val abbreviations: List<Pair<Regex, String>> = listOf(
        """\bDr\.(?=\s+[A-Z])""" to "Doctor",
        """\bMr\.""" to "Mister",
        """\bMrs\.""" to "Missus",
        """\bMs\.""" to "Miz",
        """\bProf\.""" to "Professor",
        """\bSt\.(?=\s+[A-Z])""" to "Saint",
        """\be\.\s?g\.(?:,)?""" to "for example,",
        """\bi\.\s?e\.(?:,)?""" to "that is,",
        """\betc\.""" to "et cetera.",
        """\bet al\.""" to "and colleagues",
        """\bvs\.""" to "versus",
        """\bcf\.""" to "compare",
        """\bapprox\.""" to "approximately",
        """\bFigs\.""" to "Figures",
        """\bFig\.""" to "Figure",
        """\bEqs\.""" to "Equations",
        """\bEq\.""" to "Equation",
        """\bNo\.(?=\s*\d)""" to "Number",
        """\bVol\.""" to "Volume",
        """\bCh\.""" to "Chapter",
        """\bSec\.""" to "Section",
        """\bpp\.(?=\s*\d)""" to "pages",
        """\bp\.(?=\s*\d)""" to "page",
    ).map { (pattern, replacement) -> Regex(pattern) to replacement }

    private const val BULLET_CHARS = "•▪●◦‣∙■□➢►"
    private val abbrevSuffixes = hashSetOf(
        "Dr", "Mr", "Mrs", "Ms", "Prof", "St", "g", "e", "etc", "al", "vs", "cf",
        "approx", "Figs", "Fig", "Eqs", "Eq", "No", "Vol", "Ch", "Sec", "pp", "p",
    )

    private fun hasAbbreviationDot(text: String): Boolean {
        var idx = text.indexOf('.')
        while (idx >= 0) {
            if (idx > 0 && text[idx - 1].isLetter()) {
                var start = idx - 1
                while (start > 0 && text[start - 1].isLetter() && idx - start < 7) start--
                if (idx - start <= 6 && text.substring(start, idx) in abbrevSuffixes) return true
            }
            idx = text.indexOf('.', idx + 1)
        }
        return false
    }

    private fun hasExtraWhitespace(text: String): Boolean {
        if (text.isEmpty()) return false
        if (text.first().isWhitespace() || text.last().isWhitespace()) return true
        var prevSpace = false
        for (c in text) {
            if (c == '\n' || c == '\r' || c == '\t') return true
            val isSp = c.isWhitespace()
            if (isSp && prevSpace) return true
            prevSpace = isSp
        }
        return false
    }

    private fun hasSpaceBeforePunct(text: String): Boolean {
        for (i in 1 until text.length) {
            val c = text[i]
            if ((c == ',' || c == '.' || c == ';' || c == ':' || c == '!' || c == '?') && text[i - 1].isWhitespace()) {
                return true
            }
        }
        return false
    }

    /**
     * @return the text to synthesize, or an empty string when there is nothing
     *   speakable (e.g. a segment that is only punctuation or a figure number).
     */
    fun normalize(text: String): String {
        var t = text
        if (t.contains("://") || t.contains("www.", ignoreCase = true)) {
            t = url.replace(t, " link ")
        }
        if ('@' in t) {
            t = email.replace(t) { m -> m.value.replace("@", " at ").replace(".", " dot ") }
        }
        if ('[' in t) {
            t = citation.replace(t, "")
        }
        if ('.' in t && hasAbbreviationDot(t)) {
            for ((regex, replacement) in abbreviations) t = regex.replace(t, replacement)
        }
        if ('&' in t) {
            t = t.replace("&", " and ")
        }
        if (t.any { it in BULLET_CHARS }) {
            t = bullets.replace(t, " ")
        }
        if ('–' in t || '—' in t) {
            t = numericRange.replace(t, "$1 to $2")
            t = dashBetweenWords.replace(t, ", ")
        }
        if ('-' in t) {
            t = hyphenUnitRange.replace(t, "$1 to $2")
        }
        if (hasExtraWhitespace(t)) {
            t = spaces.replace(t, " ").trim()
        }
        if (hasSpaceBeforePunct(t)) {
            t = spaceBeforePunctuation.replace(t, "$1")
        }
        if (t.none(Char::isLetterOrDigit)) return ""
        // A terminal punctuation mark gives the model a natural falling intonation
        // (headings and list items usually have none).
        if (t.last().isLetterOrDigit()) t += "."
        return t
    }
}
