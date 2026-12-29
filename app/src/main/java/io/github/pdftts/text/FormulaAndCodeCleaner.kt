package io.github.pdftts.text

/**
 * Deterministic, ultra-fast (<1 ms per sentence) cleaner that turns common
 * scientific/math symbols, inline LaTeX, Big-O notation, and noisy academic
 * artifacts into natural spoken English.
 *
 * Used directly in [RewriteMode.SMART_FAST] for clean prose and as the
 * fallback when no local LLM model has been downloaded yet.
 */
object FormulaAndCodeCleaner {

    private val latexFrac = Regex("""\\(?:d?frac)\{([^{}]+)\}\{([^{}]+)\}""")
    private val latexSqrt = Regex("""\\sqrt\{([^{}]+)\}""")
    private val latexSub = Regex("""_\{([^{}]+)\}""")
    private val latexSup = Regex("""\^\{([^{}]+)\}""")
    private val latexSimpleSup = Regex("""([A-Za-z0-9)])\^([0-9a-zA-Z]+)\b""")
    private val latexCommandMap = listOf(
        """\\alpha\b""" to "alpha",
        """\\beta\b""" to "beta",
        """\\gamma\b""" to "gamma",
        """\\delta\b""" to "delta",
        """\\epsilon\b""" to "epsilon",
        """\\varepsilon\b""" to "epsilon",
        """\\theta\b""" to "theta",
        """\\lambda\b""" to "lambda",
        """\\mu\b""" to "mu",
        """\\sigma\b""" to "sigma",
        """\\omega\b""" to "omega",
        """\\pi\b""" to "pi",
        """\\phi\b""" to "phi",
        """\\sum\b""" to "the sum of",
        """\\prod\b""" to "the product of",
        """\\int\b""" to "the integral of",
        """\\partial\b""" to "partial derivative of",
        """\\nabla\b""" to "the gradient of",
        """\\infty\b""" to "infinity",
        """\\approx\b""" to "approximately equals",
        """\\neq?\b""" to "is not equal to",
        """\\leq?\b""" to "is less than or equal to",
        """\\geq?\b""" to "is greater than or equal to",
        """\\times\b""" to "times",
        """\\cdot\b""" to "times",
        """\\in\b""" to "in",
        """\\forall\b""" to "for all",
        """\\exists\b""" to "there exists",
        """\\rightarrow\b|\\to\b""" to "approaches",
        """\\Rightarrow\b""" to "implies",
        """\\log\b""" to "log",
        """\\exp\b""" to "e to the power of",
    ).map { (pattern, replacement) -> Regex(pattern) to replacement }

    private val bigO = Regex("""\bO\(\s*([^)]+?)\s*\)""")
    private val parenCitation = Regex("""\s*\((?:[A-Z][A-Za-z\-]+(?:\s+et\s+al\.?)?(?:\s*[,&]\s*[A-Z][A-Za-z\-]+)*,?\s*\d{4}[a-z]?(?:\s*;\s*)?)+\)""")
    private val bracketClutter = Regex("""\s*\[\s*(?:\d+(?:\s*[,–—-]\s*\d+)*|citation\s+needed|sic|emphasis\s+added|note\s*\d*|[a-zA-Z])\s*\]""")
    private val unicodeSymbols = listOf(
        "≤" to " less than or equal to ",
        "≥" to " greater than or equal to ",
        "≠" to " not equal to ",
        "≈" to " approximately ",
        "≡" to " is equivalent to ",
        "∝" to " is proportional to ",
        "∈" to " in ",
        "∉" to " not in ",
        "⊆" to " subset of ",
        "∪" to " union ",
        "∩" to " intersection ",
        "∀" to " for all ",
        "∃" to " there exists ",
        "∑" to " sum of ",
        "∏" to " product of ",
        "∫" to " integral of ",
        "∂" to " partial derivative of ",
        "∇" to " gradient of ",
        "√" to " square root of ",
        "∞" to " infinity ",
        "±" to " plus or minus ",
        "×" to " times ",
        "÷" to " divided by ",
        "⇒" to " implies ",
        "⇔" to " if and only if ",
        "→" to " to ",
        "←" to " from ",
        "↔" to " between ",
        "²" to " squared",
        "³" to " cubed",
        "α" to " alpha ",
        "β" to " beta ",
        "γ" to " gamma ",
        "δ" to " delta ",
        "Δ" to " delta ",
        "ε" to " epsilon ",
        "θ" to " theta ",
        "λ" to " lambda ",
        "μ" to " mu ",
        "π" to " pi ",
        "σ" to " sigma ",
        "Σ" to " sigma ",
        "φ" to " phi ",
        "ω" to " omega ",
        "Ω" to " omega ",
        "°" to " degrees",
    )

    private val complexMathIndicator = Regex(
        """([∑∫∂∇√≤≥≠≈∀∃∈⇒⇔αβγδΔθλμσΣφωΩ]|\\(?:frac|sum|int|sqrt|partial|nabla|theta|lambda|sigma)|[A-Za-z]\^\{?[0-9a-zA-Z]+|[A-Za-z]_\{[0-9a-zA-Z]+\})""",
    )
    private val codeLikeIndicator = Regex("""(\{[^}]*;[^}]*\}|^\s*(def |fun |class |import |#include|const |let |var ))""")
    private val multiSpaces = Regex("""\s+""")
    private val tablePipe = Regex("""\s*\|\s*""")
    private val asciiArrowRight = Regex("""\s*->\s*""")
    private val asciiDoubleArrow = Regex("""\s*=>\s*""")
    private val explicitStepMarker = Regex("""\bStep\s+(\d{1,2})\s*[:.)\-–—]\s*""", RegexOption.IGNORE_CASE)
    private val inlineListMarker = Regex("""(?<=^|\n|[:;.!?]\s)(\d{1,2})[.)]\s+""")
    private val leadingNumberedSegment = Regex("""^(\d{1,2})[.)]\s+""")
    private val alreadyOrdinalLead = Regex(
        """^(?:first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|next|then|finally)\b[,:\s]""",
        RegexOption.IGNORE_CASE,
    )

    private fun ordinalWord(n: Int): String = when (n) {
        1 -> "First,"
        2 -> "Second,"
        3 -> "Third,"
        4 -> "Fourth,"
        5 -> "Fifth,"
        6 -> "Sixth,"
        7 -> "Seventh,"
        8 -> "Eighth,"
        9 -> "Ninth,"
        10 -> "Tenth,"
        else -> "Next,"
    }

    /**
     * Converts visual step/list markers ("1. ... 2. ...", "1) ... 2) ...", "Step 1: ...")
     * into natural spoken transitions ("First, ... Second, ...") while avoiding false positives
     * on years (2026), decimals (1.0), single headings ("1. Introduction"), or duplicate ordinals.
     */
    fun convertNumberedMarkersForSpeech(input: String): String {
        var t = input
        if (t.contains("step ", ignoreCase = true)) {
            t = explicitStepMarker.replace(t) { m ->
                val tail = t.substring(m.range.last + 1)
                if (alreadyOrdinalLead.containsMatchIn(tail)) "" else "${ordinalWord(m.groupValues[1].toInt())} "
            }
        }
        val matches = inlineListMarker.findAll(t).toList()
        val isSequentialList = matches.size >= 2 &&
            matches[0].groupValues[1].toIntOrNull() == 1 &&
            matches.zipWithNext().all { (a, b) ->
                val an = a.groupValues[1].toIntOrNull() ?: -1
                val bn = b.groupValues[1].toIntOrNull() ?: -1
                bn == an + 1
            }
        if (!isSequentialList) return t
        val sb = StringBuilder(t.length + matches.size * 8)
        var cursor = 0
        for (m in matches) {
            sb.append(t, cursor, m.range.first)
            val tail = t.substring(m.range.last + 1)
            val num = m.groupValues[1].toInt()
            if (!alreadyOrdinalLead.containsMatchIn(tail)) {
                sb.append(ordinalWord(num)).append(' ')
            }
            cursor = m.range.last + 1
        }
        sb.append(t, cursor, t.length)
        return sb.toString()
    }

    /**
     * Converts consecutive numbered-list segments (e.g., Segment 0: "1. ...", Segment 1: "2. ...")
     * into natural spoken ordinals ("First, ...", "Second, ...") without touching standalone headings.
     */
    fun convertNumberedSegmentsForSpeech(segments: List<Segment>): List<Segment> {
        if (segments.isEmpty()) return segments
        val result = segments.toMutableList()
        var i = 0
        while (i < result.size) {
            val firstMatch = leadingNumberedSegment.find(result[i].text)
            if (firstMatch?.groupValues?.get(1)?.toIntOrNull() == 1) {
                var end = i
                var expected = 1
                while (end < result.size) {
                    val m = leadingNumberedSegment.find(result[end].text)
                    if (m?.groupValues?.get(1)?.toIntOrNull() == expected) {
                        end++
                        expected++
                    } else {
                        break
                    }
                }
                if (end - i >= 2) {
                    for (j in i until end) {
                        val seg = result[j]
                        val m = leadingNumberedSegment.find(seg.text)!!
                        val rest = seg.text.substring(m.range.last + 1)
                        val spoken = if (alreadyOrdinalLead.containsMatchIn(rest)) {
                            rest
                        } else {
                            "${ordinalWord(m.groupValues[1].toInt())} $rest"
                        }
                        result[j] = seg.copy(text = spoken)
                    }
                    i = end
                    continue
                }
            }
            i++
        }
        return result
    }

    /** True when a segment contains dense math, LaTeX, or code that benefits from an LLM rewrite. */
    fun needsIntelligentRewrite(text: String): Boolean =
        complexMathIndicator.containsMatchIn(text) || codeLikeIndicator.containsMatchIn(text)

    /** Applies fast deterministic academic/math/code normalization for listening. */
    fun cleanForSpeech(input: String): String {
        var t = input
        // Fast-paths skip expensive regex passes on ordinary news/book prose.
        if ('(' in t) t = parenCitation.replace(t, "")
        if ('[' in t) t = bracketClutter.replace(t, "")
        if ("O(" in t) t = bigO.replace(t) { m -> "big O of ${m.groupValues[1]}" }
        if ('$' in t) t = t.replace("$", "")
        if ('|' in t) t = tablePipe.replace(t, ", ")
        if ("=>" in t) t = asciiDoubleArrow.replace(t, " leads to ")
        if ("->" in t) t = asciiArrowRight.replace(t, " to ")
        if (t.contains("step ", ignoreCase = true) || '.' in t || ')' in t) {
            t = convertNumberedMarkersForSpeech(t)
        }
        if ('\\' in t) {
            t = latexFrac.replace(t) { m -> "${m.groupValues[1]} over ${m.groupValues[2]}" }
            t = latexSqrt.replace(t) { m -> "square root of ${m.groupValues[1]}" }
            for ((regex, replacement) in latexCommandMap) t = regex.replace(t, replacement)
        }
        if ('_' in t) t = latexSub.replace(t) { m -> " sub ${m.groupValues[1]}" }
        if ('^' in t) {
            t = latexSup.replace(t) { m ->
                when (m.groupValues[1]) {
                    "2" -> " squared"
                    "3" -> " cubed"
                    else -> " to the power of ${m.groupValues[1]}"
                }
            }
            t = latexSimpleSup.replace(t) { m ->
                val base = m.groupValues[1]
                when (val exp = m.groupValues[2]) {
                    "2" -> "$base squared"
                    "3" -> "$base cubed"
                    else -> "$base to the power of $exp"
                }
            }
        }
        if (t.any { it.code > 127 }) {
            for ((symbol, spoken) in unicodeSymbols) {
                if (symbol in t) t = t.replace(symbol, spoken)
            }
        }
        if ('{' in t || '}' in t || '\\' in t) {
            t = t.replace("{", " ").replace("}", " ").replace("\\", " ")
        }
        return if ("  " in t || '\t' in t || '\n' in t) multiSpaces.replace(t, " ").trim() else t.trim()
    }
}
