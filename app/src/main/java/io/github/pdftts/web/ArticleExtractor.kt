package io.github.pdftts.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.IOException
import java.net.URI

/** Source kind shown as a badge in the Library and Now Playing screens. */
enum class SourceType { PDF, WEB, NOTE }

/** Extracted web article or plain-text note ready for segmentation. */
data class ExtractedText(
    val key: String,
    val title: String,
    val sourceType: SourceType,
    val sourceLabel: String,
    val paragraphs: List<String>,
)

/**
 * Extracts clean, listenable paragraphs from a shared URL, web page, or pasted
 * text/Markdown snippet. Strips boilerplate navigation, scripts, ads, and footers,
 * and replaces verbose fenced code blocks with concise spoken placeholders.
 */
object ArticleExtractor {

    private val urlRegex = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val fencedCodeRegex = Regex("""```[\s\S]*?```""")
    private val markdownLinkRegex = Regex("""\[([^\]]+)]\([^)]+\)""")
    private val markdownHeadingRegex = Regex("""^#{1,6}\s+""")
    private val markdownEmphasisRegex = Regex("""(\*\*|__|`|~~)""")
    private val multiSpaceRegex = Regex("""[ \t]+""")
    private val brSplitRegex = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val blankParagraphSplitRegex = Regex("""\n\s*\n+""")
    private val numberedListRegex = Regex("""\d+\.\s+.*""")
    private val gluedJsonLdSentenceRegex = Regex("""([a-z0-9”’"'][.!?]["”’']?)([A-Z])""")
    private val gluedYearCapitalRegex = Regex("""(\b(?:19|20)\d{2})([A-Z][a-z])""")
    private val embeddedTweetRegex = Regex("""\([^)]*https?://t\.co/\S+[^)]*\)\s*(?:https?://t\.co/\S+\s*)?[—–-]+\s*[^()]+\(@\w+\)\s+[A-Za-z]+\s+\d{1,2},\s*\d{4}""")
    private val footnoteSupRegex = Regex("""^\[?\d{1,2}]?$|^\*+$""")
    private val newlineSplitRegex = Regex("""\n+""")

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    /** Finds the first HTTP(S) URL inside shared text (Chrome often shares "Title - https://..."). */
    fun extractFirstUrl(raw: String): String? {
        val match = urlRegex.find(raw)?.value ?: return null
        return match.trimEnd('.', ',', ')', ']', ';', '"', '\'')
    }

    /** Handles either a URL or raw text/Markdown shared from another app or pasted in-app. */
    suspend fun extractFromSharedText(raw: String, subjectHint: String? = null): ExtractedText =
        withContext(Dispatchers.IO) {
            val trimmed = raw.trim()
            val url = extractFirstUrl(trimmed)
            if (url != null && looksPrimarilyLikeUrlShare(trimmed, url)) {
                fetchArticle(url, fallbackTitle = subjectHint)
            } else {
                parsePlainText(trimmed, titleHint = subjectHint)
            }
        }

    /** Fetches and extracts the main readable body of a web page. */
    suspend fun fetchArticle(url: String, fallbackTitle: String? = null): ExtractedText =
        withContext(Dispatchers.IO) {
            val uri = try {
                URI(url)
            } catch (e: Exception) {
                throw IOException("Invalid link: $url", e)
            }
            if (uri.scheme !in setOf("http", "https")) {
                throw IOException("Only http and https links are supported.")
            }

            val doc: Document = try {
                Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Cache-Control", "no-cache")
                    .header("Upgrade-Insecure-Requests", "1")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .header("Sec-Fetch-User", "?1")
                    .timeout(15_000)
                    .maxBodySize(4 * 1024 * 1024)
                    .followRedirects(true)
                    .get()
            } catch (e: org.jsoup.HttpStatusException) {
                val reason = when (e.statusCode) {
                    401, 403 -> "This site blocked direct fetching (HTTP ${e.statusCode}). Select the article text in Chrome and share or paste it into ListenNote."
                    404 -> "This link returned HTTP 404 (page not found)."
                    429 -> "This site rate-limited requests (HTTP 429). Try again shortly or paste the text directly."
                    else -> "This site returned HTTP ${e.statusCode}. Try pasting the article text directly."
                }
                throw IOException(reason, e)
            } catch (e: IOException) {
                throw IOException("Could not load this page. Check your connection or paste the text directly.", e)
            }

            val host = uri.host
                ?.removePrefix("www.")
                ?.removePrefix("m.")
                ?.removePrefix("mobile.")
                ?.removePrefix("amp.")
                ?: "Web article"
            val parsed = extractFromHtml(doc, url, host, fallbackTitle)
            if (parsed.paragraphs.isEmpty()) {
                throw IOException("No readable article text found at $host.")
            }
            parsed
        }

    /** Pure HTML extraction helper (also directly unit-testable on the JVM). */
    internal fun extractFromHtml(
        doc: Document,
        url: String,
        host: String,
        fallbackTitle: String? = null,
    ): ExtractedText {
        val jsonLdCandidate = if (doc.selectFirst("pre") == null) {
            extractJsonLdArticle(doc, url, host, fallbackTitle)
        } else {
            null
        }

        doc.select(
            "script, style, noscript, svg, iframe, form, nav, footer, aside, button, input, select, " +
                "figcaption, figure, dialog, [role=navigation], [role=banner], [role=contentinfo], " +
                "[role=complementary], [role=dialog], [aria-modal=true], " +
                ".cookie, .cookies, .advertisement, .ads, .sidebar, .caption, .photo-caption, " +
                ".image-caption, .subscribe, .subscription, .paywall, .newsletter, .promo, " +
                ".social-share, .share-tools, .related-articles, .also-read, .comments, .byline, " +
                ".author-bio, .breadcrumb, .breadcrumbs, .dateline, .update-time, .publish-time",
        ).remove()

        // Remove cookie/privacy/consent overlays and related/trending/sidebar recirculation blocks
        // only when they don't wrap the main article body (< 1800 chars of non-link <p> prose).
        doc.select(
            "div[id*=cookie i], div[class*=cookie i], div[id*=consent i], div[class*=consent i], " +
                "div[id*=gdpr i], div[class*=gdpr i], div[id*=onetrust i], div[class*=onetrust i], " +
                "div[id*=privacy i], div[class*=privacy i], section[class*=consent i], section[class*=cookie i], " +
                "div[id*=related i], div[class*=related i], section[id*=related i], section[class*=related i], " +
                "div[id*=trending i], div[class*=trending i], section[id*=trending i], section[class*=trending i], " +
                "div[id*=recommended i], div[class*=recommended i], section[class*=recommended i], " +
                "div[id*=most-read i], div[class*=most-read i], div[class*=most_read i], " +
                "div[id*=next-read i], div[class*=next-read i], div[id*=nextread i], div[class*=nextread i], " +
                "div[id*=also-read i], div[class*=also-read i], div[class*=also_read i], " +
                "div[id*=top-stor i], div[class*=top-stor i], div[class*=top_stor i], " +
                "div[id*=latest-news i], div[class*=latest-news i], div[class*=more-news i], " +
                "div[class*=more-stor i], div[class*=other-stor i], div[class*=must-read i], " +
                "div[class*=recirc i], div[class*=carousel i], div[class*=slider i], " +
                "div[class*=right-rail i], div[class*=right_rail i], div[class*=right-col i], div[class*=rhc i], " +
                "div[class*=sidebar i], div[class*=widget i], div[class*=story-list i], div[class*=story_list i], " +
                "div[class*=article-list i], div[class*=dont-miss i], div[class*=editors-pick i], " +
                "div[class*=popular i], section[class*=popular i], div[class*=read-more i], div[class*=read_more i]",
        ).forEach { el ->
            val cleanProseLen = el.select("p")
                .filterNot { p -> p.closest("a") != null || isLinkHeavy(p) || isNewsBoilerplate(p.text()) }
                .sumOf { it.text().length }
            if (cleanProseLen < 1800) {
                el.remove()
            }
        }

        val title = unescapeHtmlEntities(
            sequenceOf(
                doc.selectFirst("meta[property=og:title]")?.attr("content"),
                doc.selectFirst("h1")?.text(),
                doc.title().substringBefore(" | ").substringBefore(" — ").substringBefore(" - "),
                fallbackTitle,
            ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.firstOrNull() ?: host,
        )

        // Remove word-attached superscript footnote numbers (e.g. "tonnes<sup>3</sup>") without touching math (x<sup>2</sup>).
        doc.select("sup").forEach { sup ->
            val supText = sup.text().trim()
            if (!supText.matches(footnoteSupRegex)) return@forEach
            val prev = sup.previousSibling()?.toString()?.trimEnd() ?: ""
            val endsWithWord = prev.takeLastWhile(Char::isLetter).length >= 3
            if (endsWithWord || supText.startsWith("[") || supText == "*") {
                sup.remove()
            }
        }

        // Replace <pre><code> blocks with a concise spoken placeholder so students don't hear punctuation soup.
        doc.select("pre").forEach { pre ->
            val lines = pre.text().lines().count { it.isNotBlank() }
            val note = if (lines > 2) {
                "Code block of about $lines lines omitted for listening. Open the source link or bookmark this section to review it visually."
            } else {
                "Short code snippet: ${pre.text().replace(multiSpaceRegex, " ").trim().take(120)}"
            }
            pre.replaceWith(Element("p").text(note))
        }

        // Remove link-dense menus / topic lists / tag clouds (e.g., "Business | Entertainment | Bengaluru").
        doc.select("ul, ol").forEach { list ->
            val items = list.select("li")
            if (items.size >= 3) {
                val linkHeavyCount = items.count { isLinkHeavy(it) || it.text().trim().length < 24 && it.selectFirst("a") != null }
                if (linkHeavyCount.toFloat() / items.size >= 0.6f) {
                    list.remove()
                }
            }
        }

        val container = selectBestContainer(doc)
        val rawBlocks = container.select("h1, h2, h3, h4, p, li, blockquote")
        val paragraphs = mutableListOf<String>()
        val seen = HashSet<String>()

        for (el in rawBlocks) {
            if (el.tagName() == "li" && el.selectFirst("p") != null) continue
            // Skip any block wrapped inside an anchor, dominated by links, or a dense cluster of short links (any site).
            if (isLinkHeavy(el) || isLinkDenseCluster(el)) continue
            val text = el.text().replace(multiSpaceRegex, " ").trim()
            if (text.length < 3) continue
            // Skip duplicate title headings anywhere near the top (e.g. "The story so far:" deck followed by repeated <h2>).
            if (paragraphs.size <= 2 && el.tagName() in setOf("h1", "h2", "h3") && text.equals(title, ignoreCase = true)) continue
            // Never extract linked sub-headings (e.g., Related/Trending/Next Read card headlines of any length).
            if (el.tagName() in setOf("h2", "h3", "h4") && hasMeaningfulLink(el)) continue
            // Skip short 1-3 word non-sentence labels left over from topic bars or menus.
            if (el.tagName() == "li" && text.length < 20 && text.none { it == '.' || it == ':' }) continue
            // Stop immediately once we hit a trailing paywall/related-topics/next-read/newsletter footer after real content.
            if (paragraphs.size >= 2 && isEndOfArticleMarker(text)) break
            // Trim inline trailing sign-offs (e.g. "Real ending sentence. Thanks for reading. Subscribe...").
            if (paragraphs.size >= 2) {
                val trimmedInline = trimTrailingSignOff(text)
                if (trimmedInline != null) {
                    if (trimmedInline.length >= 3 && seen.add(trimmedInline)) paragraphs += trimmedInline
                    break
                }
            }
            // Skip news-site boilerplate: photo credits, timestamps, subscribe/promo CTAs, paywall cards.
            if (isNewsBoilerplate(text)) continue
            // Skip stray headline-card paragraphs that contain a significant link without terminal punctuation.
            if (el.tagName() in setOf("p", "li") && looksLikeLinkedHeadlineCard(el, text)) continue
            // Skip stray UI labels like "Live Now" or single-word section links.
            if (text.equals("Live Now", ignoreCase = true) || (text.split(' ').size <= 2 && text.none { it in ".!?:;" } && el.tagName() == "p")) continue
            if (seen.add(text)) {
                paragraphs += text
            }
        }

        val domResult = ExtractedText(
            key = "web:$url",
            title = title,
            sourceType = SourceType.WEB,
            sourceLabel = host,
            paragraphs = if (paragraphs.isNotEmpty()) paragraphs else extractBrSeparatedProse(doc),
        )
        // Prefer DOM when it has most of the story (preserves real <h2>/<p> boundaries vs stripped JSON-LD).
        // Fall back to JSON-LD only when DOM is missing or clearly truncated (e.g. teaser/JS wall).
        if (jsonLdCandidate != null) {
            val jsonLen = jsonLdCandidate.paragraphs.sumOf { it.length }
            val domLen = domResult.paragraphs.sumOf { it.length }
            if (domLen == 0 || (domLen < 250 && jsonLen >= 250) || jsonLen >= (domLen * 1.45f).toInt()) {
                return jsonLdCandidate
            }
        }
        return domResult
    }

    /** Fallback for mobile news sites (like m.economictimes.com) that render prose with <br> instead of <p>. */
    private fun extractBrSeparatedProse(doc: Document): List<String> {
        doc.select("div[class*=adContainer i], div[class*=ad-container i], div[class*=ad_container i], span[aria-live=polite]").remove()
        val bestDiv = doc.select("div")
            .filter { !isConsentOrPromoContainer(it) }
            .maxByOrNull { div ->
                div.ownText().length
            } ?: return emptyList()
        if (bestDiv.ownText().length < 200) return emptyList()
        val seen = HashSet<String>()
        val out = mutableListOf<String>()
        for (chunk in bestDiv.html().split(brSplitRegex)) {
            val frag = Jsoup.parseBodyFragment(chunk)
            if (isLinkHeavy(frag.body()) || isLinkDenseCluster(frag.body())) continue
            val text = frag.text().replace(multiSpaceRegex, " ").trim()
            if (out.size >= 2 && isEndOfArticleMarker(text)) break
            if (text.length >= 40 && !isNewsBoilerplate(text) && seen.add(text)) {
                out += text
            }
        }
        return out
    }

    /** Parses pasted text, documentation, or Markdown into clean spoken paragraphs. */
    fun parsePlainText(raw: String, titleHint: String? = null): ExtractedText {
        val withCodeNotes = fencedCodeRegex.replace(raw) { match ->
            val bodyLines = match.value.lines().drop(1).dropLast(1).count { it.isNotBlank() }
            if (bodyLines > 2) {
                "\n\nCode block of about $bodyLines lines omitted for listening. Bookmark this moment to review it later.\n\n"
            } else {
                val snippet = match.value.lines().drop(1).dropLast(1).joinToString(" ").trim().take(120)
                if (snippet.isEmpty()) "\n\n" else "\n\nCode snippet: $snippet\n\n"
            }
        }

        val paragraphs = withCodeNotes
            .replace("\r\n", "\n")
            .split(blankParagraphSplitRegex)
            .flatMap { block ->
                // Preserve standalone Markdown headings or bullet lines cleanly.
                block.lines()
                    .map { line ->
                        line.trim()
                            .replace(markdownHeadingRegex, "")
                            .replace(markdownLinkRegex, "$1")
                            .replace(markdownEmphasisRegex, "")
                            .replace(multiSpaceRegex, " ")
                            .trim()
                    }
                    .filter { it.isNotEmpty() }
                    .let { lines ->
                        if (lines.size > 1 && lines.any { it.startsWith("- ") || it.startsWith("* ") || it.matches(numberedListRegex) }) {
                            lines.map { it.removePrefix("- ").removePrefix("* ").trim() }
                        } else {
                            listOf(lines.joinToString(" "))
                        }
                    }
            }
            .filter { it.any(Char::isLetterOrDigit) && !isNewsBoilerplate(it) }

        val title = titleHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: paragraphs.firstOrNull()?.take(64)?.trimEnd('.', ',', ':', ';')
            ?: "Shared Note"

        val stableKey = "note:" + raw.hashCode().toUInt().toString(16)
        return ExtractedText(
            key = stableKey,
            title = title,
            sourceType = SourceType.NOTE,
            sourceLabel = "Note",
            paragraphs = paragraphs,
        )
    }

    private fun isLinkHeavy(el: Element): Boolean {
        val totalLen = el.text().trim().length
        if (totalLen == 0) return true
        // Elements nested inside an <a> (e.g. <a href="..."><h3>..</h3><p>..</p></a>) are always card links.
        if (el.closest("a") != null) return true
        val linkLen = el.select("a").sumOf { it.text().trim().length }
        return linkLen.toFloat() / totalLen >= 0.55f
    }

    /**
     * Site-agnostic structural check for link farms, reference lists, tag bars, and
     * related-story clusters (e.g. "Notes 1. <a>Doc 1</a> 2. <a>Doc 2</a> 3. <a>Doc 3</a>")
     * where short numbering or punctuation pushes raw link-char ratio just under 55%.
     */
    private fun isLinkDenseCluster(el: Element): Boolean {
        val links = el.select("a").filter { a -> a.text().any(Char::isLetterOrDigit) }
        if (links.size < 2) return false
        val linkTextLen = links.sumOf { it.text().trim().length }
        val nonLinkText = el.text().length - linkTextLen
        // Count non-link alphabetic words (ignores list numbers like "1.", "2." and separators).
        val totalWords = el.text().split(multiSpaceRegex).count { tok -> tok.any(Char::isLetter) }
        val linkWords = links.sumOf { a -> a.text().split(multiSpaceRegex).count { tok -> tok.any(Char::isLetter) } }
        val proseWords = (totalWords - linkWords).coerceAtLeast(0)
        // Normal prose paragraphs with 2+ inline citations have plenty of surrounding words;
        // reference/related clusters have very few non-link words per link.
        return links.size >= 3 && proseWords.toFloat() / links.size < 3.0f && nonLinkText < el.text().length * 0.70f
    }

    private fun hasMeaningfulLink(el: Element): Boolean =
        el.select("a").any { a -> a.text().any(Char::isLetterOrDigit) }

    private fun looksLikeLinkedHeadlineCard(el: Element, text: String): Boolean {
        val linkLen = el.select("a").sumOf { it.text().trim().length }
        if (linkLen == 0) return false
        val endsLikeSentence = text.last() in ".!?"
        return !endsLikeSentence && linkLen.toFloat() / text.length >= 0.35f
    }

    private fun isConsentOrPromoContainer(el: Element): Boolean {
        val sample = el.text().take(800).lowercase()
        val signals = listOf("your privacy is important", "do not sell or share", "privacy policy", "terms of service", "opt out of the sale", "manage cookies", "accept all cookies")
        return signals.count { it in sample } >= 2
    }

    private fun cleanProseLength(el: Element): Int =
        el.select("p")
            .filterNot { p -> isLinkHeavy(p) || isNewsBoilerplate(p.text()) }
            .sumOf { it.text().length }

    private fun selectBestContainer(doc: Document): Element {
        // 1. Prefer explicit article-body containers first (avoids <main> wrapping sidebars & related cards).
        val specificSelectors = listOf(
            "[itemprop=articleBody]",
            ".artText",
            ".article-body",
            ".article__body",
            ".article_body",
            ".story-body",
            ".story__body",
            ".post-content",
            ".entry-content",
        )
        specificSelectors.forEach { selector ->
            doc.select(selector)
                .filter { !isConsentOrPromoContainer(it) && cleanProseLength(it) > 200 }
                .maxByOrNull(::cleanProseLength)
                ?.let { return it }
        }

        // 2. Semantic <article> (pick the one with the most non-link prose, not just the first teaser card).
        doc.select("article")
            .filter { !isConsentOrPromoContainer(it) && cleanProseLength(it) > 200 }
            .maxByOrNull { el ->
                val proseLen = cleanProseLength(el)
                val linkLen = el.select("a").sumOf { it.text().length }
                proseLen - linkLen
            }
            ?.let { return it }

        // 3. Generic main wrappers.
        doc.select("main, [role=main], #content")
            .filter { !isConsentOrPromoContainer(it) && cleanProseLength(it) > 250 }
            .maxByOrNull { el ->
                val proseLen = cleanProseLength(el)
                val linkLen = el.select("a").sumOf { it.text().length }
                proseLen - linkLen
            }
            ?.let { return it }

        // 4. Fallback: score divs/sections by non-link, non-consent paragraph prose minus heavy link penalty.
        return doc.select("div, section")
            .filter { !isConsentOrPromoContainer(it) && it.select("p").size >= 2 }
            .maxByOrNull { el ->
                val proseLen = cleanProseLength(el)
                val linkLen = el.select("a").sumOf { it.text().length }
                proseLen - linkLen * 2
            }
            ?: doc.body()
    }

    private fun extractJsonLdArticle(
        doc: Document,
        url: String,
        host: String,
        fallbackTitle: String?,
    ): ExtractedText? {
        for (script in doc.select("script[type=application/ld+json]")) {
            val raw = script.data().trim()
            if (raw.isEmpty() || !raw.contains("articleBody")) continue
            val candidate = findArticleBody(raw) ?: continue
            val (headline, body) = candidate
            if (body.length < 250) continue
            val paragraphs = splitJsonLdBody(body)
            if (paragraphs.isEmpty() || paragraphs.sumOf { it.length } < 200) continue
            val title = unescapeHtmlEntities(
                headline?.trim()?.takeIf { it.isNotEmpty() }
                    ?: fallbackTitle?.trim()?.takeIf { it.isNotEmpty() }
                    ?: doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: host,
            )
            return ExtractedText(
                key = "web:$url",
                title = title,
                sourceType = SourceType.WEB,
                sourceLabel = host,
                paragraphs = paragraphs,
            )
        }
        return null
    }

    /** Decodes single- and double-escaped HTML entities (e.g., `IMD&amp;#039;s` -> `IMD's`). */
    internal fun unescapeHtmlEntities(raw: String): String {
        var current = raw
        repeat(2) {
            if ('&' !in current) return current
            val decoded = Parser.unescapeEntities(current, false)
            if (decoded == current) return current
            current = decoded
        }
        return current
    }

    private val gluedReferenceTailRegex = Regex("""(?:\.|\s)\s*(?:References|Sources|Bibliography)\s*\d*\.(?:\s*(?:Link\s+\d+|\[?\d+]|https?://))?.*$""")

    internal fun splitJsonLdBody(body: String): List<String> {
        val normalizedBody = unescapeHtmlEntities(body)
            .replace("\r\n", "\n")
            .replace(embeddedTweetRegex, "\n")
            .replace(gluedReferenceTailRegex, ".")
            // Split glued JSON-LD paragraphs (e.g. "drones.In a statement", "28.VIDEO", "2026Fog").
            .replace(gluedJsonLdSentenceRegex, "$1\n$2")
            .replace(gluedYearCapitalRegex, "$1\n$2")
        val out = mutableListOf<String>()
        for (rawLine in normalizedBody.split(newlineSplitRegex)) {
            val line = rawLine.replace(multiSpaceRegex, " ").trim()
            if (line.length < 3) continue
            if (out.size >= 2 && isEndOfArticleMarker(line)) break
            if (out.size >= 2) {
                val trimmedInline = trimTrailingSignOff(line)
                if (trimmedInline != null) {
                    if (trimmedInline.length >= 3) out += trimmedInline
                    break
                }
            }
            if (isNewsBoilerplate(line)) continue
            out += line
        }
        return out
    }

    private val inlineSignOffRegex = Regex(
        """\s*(?:thanks|thank\s+you)\s+for\s+reading\b.*$""",
        RegexOption.IGNORE_CASE,
    )

    /** If a paragraph contains a trailing sign-off or publisher promo footer, returns only the real text before it. */
    private fun trimTrailingSignOff(text: String): String? {
        val match = inlineSignOffRegex.find(text) ?: inlineFooterStartRegex.find(text) ?: return null
        return text.substring(0, match.range.first).trim()
    }

    private fun findArticleBody(jsonText: String): Pair<String?, String>? = runCatching {
        val trimmed = jsonText.trim()
        val nodes = mutableListOf<JSONObject>()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(nodes::add)
        } else {
            val obj = JSONObject(trimmed)
            nodes += obj
            obj.optJSONArray("@graph")?.let { graph ->
                for (i in 0 until graph.length()) graph.optJSONObject(i)?.let(nodes::add)
            }
        }
        for (node in nodes) {
            val body = node.optString("articleBody").takeIf { it.isNotBlank() } ?: continue
            val headline = node.optString("headline").takeIf { it.isNotBlank() }
            return headline to body
        }
        null
    }.getOrNull()

    // Strictly end-of-story headings and newsletter sign-offs — never promo lines that might appear mid-article.
    private val endOfArticlePatterns = listOf(
        Regex(
            """^(?:related\s+(?:topics|stories|articles|news)|more\s+from\b.{0,40}|next\s+read|read\s+next|what\s+to\s+read\s+next|also\s+read|top\s+(?:stories|news|picks)|latest\s+news|trending(?:\s+news|\s+now)?|more\s+(?:news|stories)|most\s+read|popular\s+stories|must\s+read|don['’]t\s+miss|in\s+case\s+you\s+missed(?:\s+it)?|editor['’]?s['’]?\s+picks|explore\s+more|discover\s+more|comments|references(?:\s*\d*\.?\s*(?:link\s+\d|\d+\.|\[|$).*)?|sources\s*\d*\.?|bibliography|recommended\s+for\s+you|you\s+may\s+also\s+like|catch\s+all\s+the\s+.*news)\s*[:|—-]?$""",
            RegexOption.IGNORE_CASE,
        ),
        Regex(
            """^(?:thanks\s+for\s+reading\b|thank\s+you\s+for\s+reading\b|you\s+can\s+get\s+more\s+.*in\s+my\s+(?:popular\s+)?newsletter\b|want\s+more\s+like\s+this\?\s+subscribe\b|enjoyed\s+this\s+(?:article|essay|post)\?\s+(?:subscribe|sign\s+up|share)\b|if\s+you\s+enjoyed\s+this\s+(?:article|essay|post).*(?:newsletter|subscribe)\b|more\s+from\s+[^:]{2,40}:\s+follow\s+the\s+latest\b)""",
            RegexOption.IGNORE_CASE,
        ),
    )

    private val inlineFooterStartRegex = Regex(
        """\s*(?:more\s+from\s+[^:]{2,40}:\s+follow\s+the\s+latest\b|essential\s+business\s+intelligence,.*watch\s+business\s+news\s+live\b|thanks\s+for\s+reading\b|thank\s+you\s+for\s+reading\b).*$""",
        RegexOption.IGNORE_CASE,
    )

    internal fun isEndOfArticleMarker(text: String): Boolean {
        if (text.length > 360) return false
        return endOfArticlePatterns.any { it.containsMatchIn(text) }
    }

    private val boilerplatePatterns = listOf(
        Regex("""^(?:file\s+)?photo\s*(?:credit|courtesy)?\s*[:|—-].*""", RegexOption.IGNORE_CASE),
        Regex("""^(?:image|picture|video|source|credit|illustration)\s*[:|—-].*""", RegexOption.IGNORE_CASE),
        Regex("""^updated\s*[-–—:]?\s*(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|\d).*""", RegexOption.IGNORE_CASE),
        Regex("""^published\s*[-–—:]?\s*(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec|\d).*""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:subscribe\s+to\s+(?:the\s+hindu|our|my|now)|special\s+offer|unlock\s+this\s+article|sign\s+up\s+(?:for|to)\s+(?:our|my|the)\b.{0,45}\bnewsletter|popular\s+newsletter|writes\s+the\b.{0,40}\bnewsletter\b|\bis\s+@\w+\s+on\b)""", RegexOption.IGNORE_CASE),
        Regex("""^(?:each\s+week,?\s+i\s+share\b|join\s+over\s+[\d,]+\+?\s+readers\b|enter\s+your\s+email\s+(?:below|to\s+subscribe)\b)""", RegexOption.IGNORE_CASE),
        Regex("""^(?:this\s+offer\s+is\s+only|this\s+is\s+a\s+premium\s+article|articles\s+older\s+than\s+\d+|regular\s+readers\s+deserve|you\s+have\s+reached\s+your\s+free\s+limit|read\s+the\s+rest\s+of\s+this\s+story|available\s+exclusively\s+to\s+subscribers)""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:first-time\s+subscribers|premium\s+subscribers|exclusively\s+to\s+subscribers|subscribers-?only|premium\s+article|premium\s+stories|auto-?renews?\s+at|cancel\s+anytime|uninterrupted\s+reading|exclusive\s+e-?book\s+library|e-?books?\s+library|epaper\s+access|epaper\s*\(\d+\s*editions?\)|digital\s+(?:and|&)\s+epaper|digital\s*\(web\s*&\s*app\)|articles\s+older\s+than\s+\d+\s+month|independent,\s*credible\s+journalism)""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:follow\s+us\s+on|follow\s+the\s+latest\s+.*news|watch\s+business\s+news\s+live|join\s+our\s+(?:whatsapp|telegram)|download\s+(?:the|our)\s+app|all\s+rights\s+reserved)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:your\s+privacy\s+is\s+important|review\s+our\s+terms\s+of\s+service|privacy\s+policy|by\s+continuing,?\s+you\s+agree|do\s+not\s+sell\s+or\s+share|opt\s+out\s+of\s+the\s+sale|sharing\s+of\s+personal\s+information|inform\s+the\s+ads\s+you\s+see|accept\s+all\s+cookies|manage\s+(?:your\s+)?cookie\s+preferences|we\s+use\s+cookies)\b""", RegexOption.IGNORE_CASE),
        Regex("""^(?:read\s+more|also\s+read|related\s+(?:topics|stories|articles)|recommended|trending|advertisement|sponsored)\s*[:|—-]?.*""", RegexOption.IGNORE_CASE),
        Regex("""^(?:READ|VIDEO|WATCH)\s*[,:|—-]\s+.*"""),
        Regex("""^(?:click\s+here\s+to\s+(?:view|read|download)\s+the\b|link\s+\d+\.?$).*""", RegexOption.IGNORE_CASE),
        Regex("""^(?:comments|share\s+this\s+article|print|e-?paper|subscribe|sign\s+in|log\s+in)\b.*""", RegexOption.IGNORE_CASE),
    )

    internal fun isNewsBoilerplate(text: String): Boolean {
        if (text.length > 420) return false
        return boilerplatePatterns.any { it.containsMatchIn(text) }
    }

    private fun looksPrimarilyLikeUrlShare(trimmed: String, url: String): Boolean {
        val withoutUrl = trimmed.replace(url, "").trim()
        // Shared links from browsers/news apps are typically just the URL or "Short title — URL".
        return withoutUrl.length < 180 && withoutUrl.count { it == '\n' } <= 3
    }
}
