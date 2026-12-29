package io.github.pdftts.text

import io.github.pdftts.web.ArticleExtractor
import io.github.pdftts.web.SourceType
import kotlinx.coroutines.test.runTest
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenNotePipelineTest {

    @Test
    fun `extracts first url from browser share text`() {
        val url = ArticleExtractor.extractFirstUrl("Attention Is All You Need — https://arxiv.org/abs/1706.03762.")
        assertEquals("https://arxiv.org/abs/1706.03762", url)
    }

    @Test
    fun `html extractor strips chrome and summarizes large code blocks`() {
        val html = """
            <html>
              <head><title>Transformer Notes | Blog</title></head>
              <body>
                <nav><a href="/">Home</a><a href="/about">About</a></nav>
                <article>
                  <h1>Transformer Notes</h1>
                  <p>Self-attention lets models weigh every token in parallel across the sequence.</p>
                  <pre>
                    fun attention(q: Tensor, k: Tensor, v: Tensor): Tensor {
                      val scores = matmul(q, k.transpose())
                      val weights = softmax(scores)
                      return matmul(weights, v)
                    }
                  </pre>
                  <p>This improves training efficiency significantly.</p>
                </article>
                <footer>Copyright 2026</footer>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://example.com/post", "example.com")
        assertEquals(SourceType.WEB, parsed.sourceType)
        assertEquals("Transformer Notes", parsed.title)
        assertTrue(parsed.paragraphs.any { it.contains("Self-attention") })
        assertTrue(parsed.paragraphs.any { it.contains("Code block of about") })
        assertFalse(parsed.paragraphs.any { it.contains("Copyright 2026") })
    }

    @Test
    fun `formula cleaner converts latex, unicode math, big-o, and citations`() {
        val cleaned = FormulaAndCodeCleaner.cleanForSpeech(
            "Using (Vaswani et al., 2017), loss is $\\frac{a}{b}$ with O(n log n) and θ ≤ π²."
        )
        assertFalse(cleaned.contains("Vaswani"))
        assertTrue(cleaned.contains("a over b"))
        assertTrue(cleaned.contains("big O of n log n"))
        assertTrue(cleaned.contains("theta"))
        assertTrue(cleaned.contains("less than or equal to"))
        assertTrue(cleaned.contains("pi squared"))
    }

    @Test
    fun `detects formulas needing llm rewrite vs plain prose`() {
        assertTrue(FormulaAndCodeCleaner.needsIntelligentRewrite("We minimize ∇_θ L(θ) over all batches."))
        assertTrue(FormulaAndCodeCleaner.needsIntelligentRewrite("Complexity is \\frac{n}{2} for each pass."))
        assertFalse(FormulaAndCodeCleaner.needsIntelligentRewrite("Students listen while commuting on the morning train."))
    }

    @Test
    fun `section detector finds academic headings`() {
        val segments = listOf(
            Segment(0, "Abstract", 0, true),
            Segment(1, "This paper introduces a fast offline reader.", 0, true),
            Segment(2, "2.1 Architecture", 1, true),
            Segment(3, "We use sequential model loading.", 1, true),
            Segment(4, "Conclusion", 2, true),
        )
        val sections = SectionDetector.detect(segments)
        assertEquals(listOf("Abstract", "2.1 Architecture", "Conclusion"), sections.map { it.title })
    }

    @Test
    fun `key takeaways mode condenses long documents`() = runTest {
        val segments = (0 until 40).map { i ->
            val text = when (i) {
                0 -> "Abstract"
                1 -> "We propose an efficient on-device study reader for students."
                20 -> "Results show our approach outperforms baseline latency by four times."
                38 -> "Conclusion"
                39 -> "Overall, students can listen cleanly on 6 GB RAM phones."
                else -> "Background implementation detail number $i covering routine configuration steps."
            }
            Segment(i, text, i / 10, true)
        }
        val briefing = DeterministicSpeechRewriter().rewriteSegments(segments, RewriteMode.KEY_TAKEAWAYS)
        assertTrue(briefing.size < segments.size)
        assertTrue(briefing.any { it.text.contains("outperforms baseline") })
        assertTrue(briefing.any { it.text.contains("6 GB RAM") })
    }

    @Test
    fun `ram advisor picks right local llm tier for 2gb, 6gb, 8gb, and 12gb devices`() {
        assertEquals(LocalLlmCatalog.qwen3_06b.id, LocalLlmCatalog.recommendForRamGb(2.0).id)
        assertEquals(LocalLlmCatalog.qwen35_08b.id, LocalLlmCatalog.recommendForRamGb(6.0).id)
        assertEquals(LocalLlmCatalog.qwen3_17b.id, LocalLlmCatalog.recommendForRamGb(8.0).id)
        assertEquals(LocalLlmCatalog.gemma4_e2b.id, LocalLlmCatalog.recommendForRamGb(12.0).id)
    }

    @Test
    fun `html extractor strips news timestamps, photo credits, and subscribe promos`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Diplomatic Update</h1>
                  <p>Updated - December 28, 2026 09:48 pm IST</p>
                  <p>File photo credit: Reuters</p>
                  <p>Leaders met for talks in Havana to discuss regional stability and trade.</p>
                  <p>Subscribe to The Hindu for unlimited digital access and special offers.</p>
                  <p>Also Read: Previous summit takeaways</p>
                  <p>Analysts expect further discussions later this month.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://www.thehindu.com/news/test", "thehindu.com")
        assertEquals(2, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs.any { it.contains("Leaders met for talks") })
        assertTrue(parsed.paragraphs.any { it.contains("Analysts expect") })
        assertFalse(parsed.paragraphs.any { it.contains("Reuters") || it.contains("Subscribe") || it.contains("Updated") })
    }

    @Test
    fun `narrator guidelines recognize SKIP responses from small models`() {
        assertTrue(io.github.pdftts.ai.NarratorGuidelines.isSkipResponse("SKIP"))
        assertTrue(io.github.pdftts.ai.NarratorGuidelines.isSkipResponse(" skip. "))
        assertTrue(io.github.pdftts.ai.NarratorGuidelines.isSkipResponse("[SKIP]"))
        assertFalse(io.github.pdftts.ai.NarratorGuidelines.isSkipResponse("Do not skip this important finding."))
        val cleaned = io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput("Summary:\n- **Key point** here.")
        assertEquals("Key point here.", cleaned)
    }

    @Test
    fun `html extractor drops navigation menus and topic links inside article`() {
        val html = """
            <html>
              <body>
                <article>
                  <ul>
                    <li><a href="/live">Live Now</a></li>
                    <li><a href="/business">Business</a></li>
                    <li><a href="/entertainment">Entertainment</a></li>
                    <li><a href="/life">Life &amp; Style</a></li>
                    <li><a href="/tech">Technology</a></li>
                    <li><a href="/bengaluru">Bengaluru</a></li>
                    <li><a href="/brandhub">Brandhub</a></li>
                  </ul>
                  <h1>Main Story Headline</h1>
                  <p>Live Now</p>
                  <p>Diplomats resumed negotiations on Monday morning with a focus on trade stability.</p>
                  <p>Both sides described the first session as constructive and scheduled follow-up talks.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://www.thehindu.com/world/test", "thehindu.com")
        assertEquals("Main Story Headline", parsed.title)
        assertEquals(2, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it in listOf("Live Now", "Business", "Entertainment", "Bengaluru", "Brandhub") })
        assertTrue(parsed.paragraphs.first().startsWith("Diplomats resumed"))
    }

    @Test
    fun `html extractor stops cleanly before paywall and related topics footer`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Story Headline</h1>
                  <p>First real paragraph describing the main event clearly.</p>
                  <p>Second real paragraph with key quotes and official response.</p>
                  <p>Third real paragraph wrapping up the diplomatic context.</p>
                  <p>Articles older than 1 month are part of The Hindu archives, available only to our premium subscribers.</p>
                  <p>The Hindu Digital (web &amp; app)</p>
                  <p>The Hindu ePaper (23 editions)</p>
                  <p>Exclusive e-book library</p>
                  <p>This offer is only for first-time subscribers.</p>
                  <p>Auto-renews at ₹199/ month after trial.</p>
                  <p>Cancel anytime.</p>
                  <p>Regular readers deserve uninterrupted reading.</p>
                  <p>Related Topics</p>
                  <p>Unrelated trailing footer sentence.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://www.thehindu.com/world/test", "thehindu.com")
        assertEquals(3, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.contains("subscribers") || it.contains("ePaper") || it.contains("Related Topics") || it.contains("Cancel anytime") })
    }

    @Test
    fun `html extractor drops exclusive subscriber upsell card`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Story Headline</h1>
                  <p>First real paragraph describing the diplomatic briefing.</p>
                  <p>Second real paragraph about regional fuel supplies.</p>
                  <p>Third real paragraph quoting officials in Havana.</p>
                  <p>This is a premium article, available exclusively to subscribers.</p>
                  <p>The Hindu delivers independent, credible journalism that explains events with depth, context, and perspective.</p>
                  <p>Digital and ePaper access</p>
                  <p>Premium stories and opinions</p>
                  <p>An ever-growing e-books library</p>
                  <p>Subscribers-only webinars are available.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://www.thehindu.com/world/test2", "thehindu.com")
        assertEquals(3, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.contains("subscribers") || it.contains("ePaper") || it.contains("e-books") || it.contains("webinars") })
    }

    @Test
    fun `inline mid-article subscribe box is skipped without cutting off rest of story`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Weather Report</h1>
                  <p>Heavy rainfall lashed parts of northern India early Monday morning.</p>
                  <p>Temperatures dipped sharply across Delhi and nearby districts.</p>
                  <p>Meteorologists expect cold winds to persist through Wednesday.</p>
                  <p>This is a premium article, available exclusively to subscribers.</p>
                  <p>Subscribe to our newsletter for daily weather briefings.</p>
                  <p>Commuters faced slower traffic along major arterial roads during the morning rush.</p>
                  <p>Related Topics</p>
                  <p>More footer noise after the article ended.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://example.com/weather", "example.com")
        assertEquals(4, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs.any { it.contains("Commuters faced slower traffic") })
        assertFalse(parsed.paragraphs.any { it.contains("subscribers") || it.contains("newsletter") || it.contains("footer noise") })
    }

    @Test
    fun `html extractor stops cleanly at More from Publisher footer`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Delhi Weather</h1>
                  <p>Light rain lowered maximum temperatures across the capital on Monday.</p>
                  <p>The meteorological department forecast chilly winds over the next 48 hours.</p>
                  <p>Schools in several northern districts adjusted morning timings.</p>
                  <p>More from NDTV Profit</p>
                  <p>Follow the latest India news and politics, government, courts, and major developments from across the country.</p>
                  <p>Watch business news live and latest stories on NDTV Profit.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(Jsoup.parse(html), "https://www.ndtvprofit.com/india/test", "ndtvprofit.com")
        assertEquals(3, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.contains("More from") || it.contains("NDTV Profit") })
    }

    @Test
    fun `html extractor skips Economic Times style privacy and consent overlay`() {
        val html = """
            <html>
              <body>
                <div class="gdpr-consent-modal">
                  <p>Your privacy is important to us. We encourage you to review our terms of service and privacy policy.</p>
                  <p>By continuing, you agree to the terms listed here.</p>
                  <p>In case you want to opt out, please click Do Not Sell or Share My Personal Information link in the footer of this page.</p>
                  <p>Opt out of the sale or sharing of personal information. We won't sell or share your personal information to inform the ads you see.</p>
                </div>
                <div class="artText">
                  <h1>Market Rally Continues</h1>
                  <p>Indian benchmark indices climbed steadily during afternoon trading on Tuesday.</p>
                  <p>Banking and IT stocks led the gains amid upbeat global cues and strong earnings.</p>
                  <p>Investors are now watching upcoming central bank commentary for policy direction.</p>
                </div>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://economictimes.indiatimes.com/markets/test",
            "economictimes.indiatimes.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs.first().startsWith("Indian benchmark indices"))
        assertFalse(parsed.paragraphs.any { it.contains("privacy", ignoreCase = true) || it.contains("Do Not Sell", ignoreCase = true) })
    }

    @Test
    fun `smart polish rejects truncation and never skips long story chunks`() {
        val longChunk = "Thieves drilled through the basement wall of the bank branch overnight and accessed several safety deposit lockers before triggering a silent alarm. Police launched an investigation reviewing CCTV footage from nearby streets and interviewing night watchmen on duty."
        // SKIP on a real long chunk must be ignored (keep original!).
        assertEquals(longChunk, io.github.pdftts.ai.NarratorGuidelines.acceptPolishedChunk(longChunk, "SKIP"))
        // Accidental over-shortening (<60%) must fall back to original full text!
        assertEquals(longChunk, io.github.pdftts.ai.NarratorGuidelines.acceptPolishedChunk(longChunk, "Thieves robbed a bank."))
        // Short pure-promo chunk MAY be skipped.
        assertEquals(null, io.github.pdftts.ai.NarratorGuidelines.acceptPolishedChunk("Subscribe now for daily alerts.", "SKIP"))
        // Faithful polish preserving length is accepted cleanly.
        val goodPolish = "Overnight, thieves drilled through the bank's basement wall and broke into several safety deposit lockers before triggering a silent alarm. Police are reviewing CCTV footage from nearby streets and speaking with the night watchmen."
        assertEquals(goodPolish, io.github.pdftts.ai.NarratorGuidelines.acceptPolishedChunk(longChunk, goodPolish))
    }

    @Test
    fun `html extractor drops linked headline cards, next read, and trending sidebars`() {
        val html = """
            <html>
              <body>
                <main>
                  <div class="artText">
                    <h1>Trump says Cuba strike was complete success</h1>
                    <p>President Trump said on Monday that the overnight strike on military sites in Havana achieved every stated objective and warned against retaliation.</p>
                    <p>Pentagon officials briefed lawmakers later in the day on operational outcomes and regional naval readiness following the operation.</p>
                    <div class="also-read-widget">
                      <a href="/other-1"><h3>Secret study flags U.S. Air Force failures in Iran war, warns of China risk</h3></a>
                    </div>
                    <p>Diplomatic envoys urged restraint while regional airspace remained partially restricted for commercial flights.</p>
                    <p>Next read</p>
                    <h3><a href="/other-2">Rahul Gandhi lists charges against ruling party ahead of parliament session</a></h3>
                    <a href="/other-3"><p>Israeli forces kill four in Gaza as ceasefire talks stall in Cairo.</p></a>
                  </div>
                  <div class="trending-stories">
                    <h3><a href="/trend-1">What lies ahead for Hasina after court verdict in Dhaka</a></h3>
                    <p><a href="/trend-2">Ukraine strikes Russia energy depot overnight with long-range drones</a></p>
                  </div>
                </main>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://economictimes.indiatimes.com/news/international/world-news/test",
            "economictimes.indiatimes.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs.all { it.contains("Trump") || it.contains("Pentagon") || it.contains("Diplomatic") })
        assertFalse(parsed.paragraphs.any {
            it.contains("Air Force") || it.contains("Rahul Gandhi") || it.contains("Hasina") ||
                it.contains("Israeli forces") || it.contains("Ukraine") || it.contains("Next read", ignoreCase = true)
        })
    }

    @Test
    fun `html extractor picks clean article body even when sidebar has many linked paragraphs`() {
        val html = """
            <html>
              <body>
                <div class="main-wrapper">
                  <div class="story-content" itemprop="articleBody">
                    <h1>Central Bank Policy Note</h1>
                    <p>The reserve bank kept benchmark lending rates unchanged while signaling cautious optimism on inflation easing across food and fuel.</p>
                    <p>Economists surveyed before the announcement had largely expected a pause to allow earlier liquidity measures to filter through credit markets.</p>
                    <p>Governor remarks emphasized monitoring monsoon rainfall and global crude volatility over the next two quarters.</p>
                  </div>
                  <div class="right-rail">
                    <h3><a href="/a">Global markets rally sharply after unexpected jobs report release in Washington</a></h3>
                    <p><a href="/b">Tech giants expand artificial intelligence server investments across Asia Pacific regions</a></p>
                    <p><a href="/c">Automakers report higher electric vehicle deliveries despite tighter financing costs</a></p>
                  </div>
                </div>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://economictimes.indiatimes.com/markets/test-policy",
            "economictimes.indiatimes.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs.first().startsWith("The reserve bank"))
        assertFalse(parsed.paragraphs.any { it.contains("Global markets") || it.contains("Tech giants") || it.contains("Automakers") })
    }

    @Test
    fun `key takeaways fallback condenses medium 10-segment articles`() = runTest {
        val segments = (0 until 10).map { i ->
            Segment(
                index = i,
                text = "Paragraph $i provides detailed context regarding diplomatic negotiations, regional security responses, and trade implications across the region.",
                page = 0,
                endsParagraph = true,
            )
        }
        val full = DeterministicSpeechRewriter().rewriteSegments(segments, RewriteMode.FULL_READ)
        val briefing = DeterministicSpeechRewriter().rewriteSegments(segments, RewriteMode.KEY_TAKEAWAYS)
        assertEquals(10, full.size)
        assertTrue("Expected briefing (${briefing.size}) to be shorter than full (${full.size})", briefing.size < full.size)
    }

    @Test
    fun `json-ld body splitter separates glued paragraphs and drops inline Also Read`() {
        // Android org.json is stubbed on JVM unit tests, so exercise the splitter directly here.
        val body = "US President Donald Trump on Monday claimed that the US military had carried out a precision strike against Cuba, destroying a military facility and naval shipyard at the Port of Havana.In a statement posted on Truth Social, Trump said the operation was launched by US Southern Command to eliminate Cuba's offensive drone and missile programme.Also Read: Why did the US bomb military sites in Cuba's Havana?He alleged that the facility was being used to build, assemble and test attack drones that could threaten shipping lanes and aircraft."
        val paragraphs = ArticleExtractor.splitJsonLdBody(body)
        assertEquals(3, paragraphs.size)
        assertTrue(paragraphs[0].startsWith("US President Donald Trump"))
        assertTrue(paragraphs[1].startsWith("In a statement posted"))
        assertTrue(paragraphs[2].startsWith("He alleged that"))
        assertFalse(paragraphs.any { it.contains("Also Read:") })
    }

    @Test
    fun `html extractor falls back to br-separated prose when site omits p tags`() {
        val html = """
            <html>
              <body>
                <div class="etBody">
                  US President Donald Trump said the overnight operation targeted naval facilities near Havana after days of heightened tensions in the Caribbean.<br/>
                  <div class="VWhOK adContainer">Ad placeholder text</div><br/>
                  Pentagon officials told lawmakers the mission destroyed drone storage sites and warned against any retaliatory action toward US vessels.<br/>
                  Diplomatic envoys urged calm as regional airspace remained temporarily restricted for commercial carriers overnight.
                </div>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://m.economictimes.com/news/defence/br-test",
            "m.economictimes.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.contains("Ad placeholder") })
    }

    @Test
    fun `html extractor cuts off trailing newsletter signup sign-off cleanly`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Creative Work and the Bus Station Theory</h1>
                  <p>The best work often comes from seeing how your efforts diverge from everyone else on the same route.</p>
                  <p>Each bus stop represents a year of creative activity, and staying on the bus reveals your original voice.</p>
                  <p>To find a breakthrough, keep creating steadily and revise your path as you learn.</p>
                  <p>Thanks for reading. You can get more actionable ideas in my popular newsletter.</p>
                  <p>Each week, I share 3 short ideas from me, 2 quotes from others, and 1 question to think about.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://jamesclear.com/stay-on-the-bus",
            "jamesclear.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any {
            it.contains("Thanks for reading", ignoreCase = true) ||
                it.contains("newsletter", ignoreCase = true) ||
                it.contains("Each week", ignoreCase = true)
        })
    }

    @Test
    fun `html extractor trims inline Thanks for reading appended to last paragraph`() {
        val html = """
            <html>
              <body>
                <article>
                  <h1>Creative Work</h1>
                  <p>First paragraph describing the core lesson about persistence.</p>
                  <p>Second paragraph explaining how daily practice builds your own style.</p>
                  <p>Staying on the bus long enough lets your unique work emerge. Thanks for reading. You can get more actionable ideas in my popular newsletter.</p>
                  <p>Each week, I share 3 short ideas from me, 2 quotes from others, and 1 question.</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://jamesclear.com/inline-outro",
            "jamesclear.com",
        )
        assertEquals(3, parsed.paragraphs.size)
        assertEquals("Staying on the bus long enough lets your unique work emerge.", parsed.paragraphs.last())
    }

    @Test
    fun `tts batcher groups short sentences and distributes highlight markers`() {
        val segments = listOf(
            Segment(0, "Short sentence one.", 0, endsParagraph = false),
            Segment(1, "Short sentence two.", 0, endsParagraph = false),
            Segment(2, "Short sentence three.", 0, endsParagraph = true),
            Segment(3, "A".repeat(160), 0, endsParagraph = true),
        )
        val b1 = io.github.pdftts.playback.TtsBatcher.nextBatch(segments, 0, enableBatching = true)!!
        assertEquals(0, b1.startIndex)
        assertEquals(1, b1.endIndex)
        assertEquals(1, b1.endListIndex)
        assertEquals("Short sentence one. Short sentence two.", b1.joinedText)
        val markers = io.github.pdftts.playback.TtsBatcher.frameMarkersForBatch(b1, totalSamples = 3000, baseFrame = 0L)
        assertEquals(2, markers.size)
        assertEquals(0, markers[0].first)
        assertTrue(markers[1].second > markers[0].second)

        val b2 = io.github.pdftts.playback.TtsBatcher.nextBatch(segments, 3, enableBatching = true)!!
        assertEquals(3, b2.startIndex)
        assertEquals(3, b2.endIndex)

        val single = io.github.pdftts.playback.TtsBatcher.nextBatch(segments, 0, enableBatching = false)!!
        assertEquals(0, single.startIndex)
        assertEquals(0, single.endIndex)
    }

    @Test
    fun `tts disk cache pcm16 round-trip preserves waveform within quantization tolerance`() {
        val input = floatArrayOf(0f, 0.5f, -0.5f, 1.0f, -1.0f, 0.1234f)
        val bytes = io.github.pdftts.playback.TtsAudioCache.floatToPcm16(input)
        assertEquals(input.size * 2, bytes.size)
        val out = io.github.pdftts.playback.TtsAudioCache.pcm16ToFloat(bytes)
        assertEquals(input.size, out.size)
        for (i in input.indices) {
            assertTrue("Sample $i mismatch: ${input[i]} vs ${out[i]}", kotlin.math.abs(input[i] - out[i]) < 0.001f)
        }
    }

    @Test
    fun `fast seek clause splitter breaks long sentences on natural punctuation`() {
        val longSentence = "When you stay on the same creative route for years, your work naturally begins to diverge from everyone else around you."
        val (head, tail) = io.github.pdftts.playback.TtsBatcher.splitFirstClauseForFastSeek(longSentence, maxFirstChars = 80)
        assertTrue(head.endsWith(","))
        assertTrue(tail != null && tail.startsWith("your work"))
        assertEquals(longSentence, "$head $tail")

        val shortSentence = "Keep moving forward."
        val (shortHead, shortTail) = io.github.pdftts.playback.TtsBatcher.splitFirstClauseForFastSeek(shortSentence)
        assertEquals(shortSentence, shortHead)
        assertEquals(null, shortTail)
    }

    @Test
    fun `efficiency thread picker selects lowest count comfortably faster than real time`() {
        val flagshipMeasurements = listOf(2 to 0.48f, 3 to 0.36f, 4 to 0.31f, 6 to 0.28f)
        assertEquals(2, io.github.pdftts.tts.SpeechEngine.pickEfficientThreads(flagshipMeasurements, fallbackThreads = 3))

        val midRangeMeasurements = listOf(2 to 0.92f, 3 to 0.64f, 4 to 0.52f, 6 to 0.49f)
        assertEquals(4, io.github.pdftts.tts.SpeechEngine.pickEfficientThreads(midRangeMeasurements, fallbackThreads = 3))

        val slowMeasurements = listOf(2 to 1.6f, 3 to 1.2f, 4 to 1.05f, 6 to 0.98f)
        assertEquals(6, io.github.pdftts.tts.SpeechEngine.pickEfficientThreads(slowMeasurements, fallbackThreads = 3))
    }

    @Test
    fun `tts batcher steady state groups up to three short sentences`() {
        val segments = listOf(
            Segment(0, "One short sentence.", 0, endsParagraph = false),
            Segment(1, "Two short sentences.", 0, endsParagraph = false),
            Segment(2, "Three short sentences.", 0, endsParagraph = true),
            Segment(3, "Four short sentences.", 0, endsParagraph = true),
        )
        val steady = io.github.pdftts.playback.TtsBatcher.nextBatch(
            segments,
            0,
            enableBatching = true,
            maxChars = io.github.pdftts.playback.TtsBatcher.KOKORO_STEADY_MAX_CHARS,
            maxSegments = io.github.pdftts.playback.TtsBatcher.KOKORO_STEADY_MAX_SEGMENTS,
        )!!
        assertEquals(0, steady.startIndex)
        assertEquals(2, steady.endIndex)
        assertEquals(3, steady.segmentCharLengths.size)
    }

    @Test
    fun `formula cleaner fast path keeps plain prose intact and cleans symbols`() {
        val plain = "The market rose steadily after the central bank kept rates unchanged."
        assertEquals(plain, FormulaAndCodeCleaner.cleanForSpeech(plain))

        val withMath = "The error bound is O(n log n) [12] and x^2 + α ≤ β."
        val cleaned = FormulaAndCodeCleaner.cleanForSpeech(withMath)
        assertTrue(cleaned.contains("big O of n log n"))
        assertTrue(cleaned.contains("x squared"))
        assertTrue(cleaned.contains("alpha"))
        assertTrue(cleaned.contains("less than or equal to"))
        assertFalse(cleaned.contains("[12]"))
    }

    @Test
    fun `narrator guidelines strip leaked script headers and reject dropped openers`() {
        val leaked = "ListenNote:\n[Start of audiobook script]\n[pause]\nMachine learning runs locally on phones."
        assertEquals(
            "Machine learning runs locally on phones.",
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(leaked),
        )
        val original = "First important sentence stays here. Second sentence follows cleanly. Third sentence wraps up the point."
        val droppedOpener = "Second sentence follows cleanly. Third sentence wraps up the point."
        assertEquals(original, io.github.pdftts.ai.NarratorGuidelines.acceptPolishedChunk(original, droppedOpener))
    }

    @Test
    fun `tts disk cache hasCached tracks entries across clearMemory and clearAll`() {
        val dir = kotlin.io.path.createTempDirectory("pdftts_cache_test").toFile()
        try {
            val cache = io.github.pdftts.playback.TtsAudioCache(diskDir = dir)
            val voice = io.github.pdftts.tts.VoiceRef("kokoro-int8-multi-lang-v1_0", 0)
            val samples = floatArrayOf(0.1f, -0.2f, 0.3f, -0.4f)
            assertFalse(cache.hasCached("doc-1", 0, "Hello world.", voice, 1.0f))

            cache.put("doc-1", 0, "Hello world.", voice, 1.0f, samples)
            assertTrue(cache.hasCached("doc-1", 0, "Hello world.", voice, 1.0f))
            assertTrue(cache.diskUsageBytes() > 0L)

            cache.clearMemory()
            assertTrue(cache.hasCached("doc-1", 0, "Hello world.", voice, 1.0f))

            cache.clearAll()
            assertFalse(cache.hasCached("doc-1", 0, "Hello world.", voice, 1.0f))
            assertEquals(0L, cache.diskUsageBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `tts disk cache streaming decode preserves samples across buffer boundaries`() {
        val dir = kotlin.io.path.createTempDirectory("pdftts_stream_decode_test").toFile()
        try {
            val cache = io.github.pdftts.playback.TtsAudioCache(diskDir = dir)
            val voice = io.github.pdftts.tts.VoiceRef("kokoro-int8-multi-lang-v1_0", 0)
            // > 2x the 4096-sample decode buffer to exercise multi-chunk boundary reads.
            val samples = FloatArray(10_503) { i -> kotlin.math.sin(i * 0.03f) }
            cache.put("doc-stream", 0, "Long waveform.", voice, 1.0f, samples)
            val decoded = cache.get("doc-stream", 0, "Long waveform.", voice, 1.0f)!!
            assertEquals(samples.size, decoded.size)
            for (i in listOf(0, 4095, 4096, 8191, 8192, samples.lastIndex)) {
                assertTrue("Sample $i mismatch: ${samples[i]} vs ${decoded[i]}", kotlin.math.abs(samples[i] - decoded[i]) < 0.001f)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `resolveSampleRate prefers in-memory then persisted then engine default`() {
        assertEquals(
            24_000,
            io.github.pdftts.playback.ReaderPlayer.resolveSampleRate(
                inMemoryRate = 24_000,
                persistedRate = 16_000,
                engineType = io.github.pdftts.tts.EngineType.PIPER_VITS,
            ),
        )
        assertEquals(
            16_000,
            io.github.pdftts.playback.ReaderPlayer.resolveSampleRate(
                inMemoryRate = 0,
                persistedRate = 16_000,
                engineType = io.github.pdftts.tts.EngineType.PIPER_VITS,
            ),
        )
        assertEquals(
            24_000,
            io.github.pdftts.playback.ReaderPlayer.resolveSampleRate(
                inMemoryRate = 0,
                persistedRate = null,
                engineType = io.github.pdftts.tts.EngineType.KOKORO,
            ),
        )
        assertEquals(
            22_050,
            io.github.pdftts.playback.ReaderPlayer.resolveSampleRate(
                inMemoryRate = 0,
                persistedRate = null,
                engineType = io.github.pdftts.tts.EngineType.PIPER_VITS,
            ),
        )
    }

    @Test
    fun `narrator guidelines convert numbered steps and avoid duplicate ordinals or year false positives`() {
        val rawSteps = "1. Open the app.\n2. Pick a voice.\n3. Tap play."
        assertEquals(
            "First, Open the app. Second, Pick a voice. Third, Tap play.",
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(rawSteps),
        )

        val inlineSteps = "Follow these steps: 1) Download the model. 2) Select it. 3) Press play."
        assertEquals(
            "Follow these steps: First, Download the model. Second, Select it. Third, Press play.",
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(inlineSteps),
        )

        val explicitSteps = "Step 1: Open settings. Step 2: Check storage."
        assertEquals(
            "First, Open settings. Second, Check storage.",
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(explicitSteps),
        )

        val alreadyOrdinal = "1. First, take a breath.\n2. Second, begin reading."
        assertEquals(
            "First, take a breath. Second, begin reading.",
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(alreadyOrdinal),
        )

        val yearAndDecimal = "In 2026. The release 1.0 was replaced by 2.5 quickly."
        assertEquals(
            yearAndDecimal,
            io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(yearAndDecimal),
        )
    }

    @Test
    fun `deterministic rewriter turns multi-segment numbered lists and table pipes into spoken audio`() = runTest {
        val segments = listOf(
            Segment(0, "1. Install ListenNote on your phone.", 0, endsParagraph = true),
            Segment(1, "2. Pick a Kokoro voice for natural narration.", 0, endsParagraph = true),
            Segment(2, "3. Latency: 12ms | RAM: 4GB -> smooth playback.", 0, endsParagraph = true),
        )
        val out = DeterministicSpeechRewriter().rewriteSegments(segments, RewriteMode.FULL_READ)
        assertTrue(out[0].text.startsWith("First, "))
        assertTrue(out[1].text.startsWith("Second, "))
        assertTrue(out[2].text.startsWith("Third, "))
        assertFalse(out[2].text.contains("|"))
        assertFalse(out[2].text.contains("->"))
        assertTrue(out[2].text.contains(" to "))
    }

    @Test
    fun `llm prompts explicitly cover eyes-free listening ordinals and visual cues`() {
        val polish = io.github.pdftts.ai.NarratorGuidelines.CHUNK_POLISH_PROMPT
        val briefing = io.github.pdftts.ai.NarratorGuidelines.BRIEFING_SUMMARY_PROMPT
        assertTrue(polish.contains("First,") && polish.contains("Second,"))
        assertTrue(polish.contains("table", ignoreCase = true) && polish.contains("ear", ignoreCase = true))
        assertTrue(briefing.contains("cannot see", ignoreCase = true) || briefing.contains("eyes-free", ignoreCase = true))
        assertTrue(briefing.contains("First,", ignoreCase = true) || briefing.contains("numbered", ignoreCase = true))
        assertTrue(io.github.pdftts.ai.NarratorGuidelines.COMPACT_CHUNK_POLISH_PROMPT.length < polish.length / 2)
    }

    @Test
    fun `article extractor unescapes double-encoded entities splits glued digits and drops VIDEO or READ cards`() {
        val rawBody = "The IMD forecast rain on December 28.VIDEO, Parts of Delhi received rainfall (https://t.co/abc) — Press Trust of India (@PTI_News) December 28, 2026Fog is the other concern. Temperatures drop after December 30.Rain is likely in Himachal&amp;#039;s hills.READ, Red Alert: Heavy Snowfall Likely In Himachal&amp;#039;s Lahaul-Spiti"
        val paragraphs = ArticleExtractor.splitJsonLdBody(rawBody)
        assertFalse(paragraphs.any { it.contains("&amp;") || it.contains("&#039;") })
        assertFalse(paragraphs.any { it.startsWith("VIDEO,") || it.startsWith("READ,") })
        assertTrue(paragraphs.any { it.contains("Himachal's hills") })
        assertTrue(paragraphs.any { it.contains("Fog is the other concern") })
        assertEquals("Check IMD's Forecast", ArticleExtractor.unescapeHtmlEntities("Check IMD&amp;#039;s Forecast"))

        // Trailing publisher promo glued into a long >260-char footer paragraph must still be cut cleanly.
        val footerHtml = """
            <html><body><article>
              <p>Isolated to scattered rain is forecast in Tamil Nadu and Puducherry until January 1.</p>
              <p>Kerala is likely to receive showers between December 30 and January 1, and coastal Andhra Pradesh on December 29 and 30.</p>
              <p>More from NDTV Profit: Follow the latest India news on politics, government, courts and major developments from across the country. Essential Business Intelligence, Sharp Market Insights, Practical Personal Finance Advice, Daily Fuel, Gold and Silver Prices, Watch Business News Live and Latest Stories — On NDTV Profit.</p>
            </article></body></html>
        """.trimIndent()
        val footerParsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(footerHtml),
            "https://www.ndtvprofit.com/india/test-footer",
            "ndtvprofit.com",
        )
        assertEquals(2, footerParsed.paragraphs.size)
        assertFalse(footerParsed.paragraphs.any { it.contains("More from NDTV Profit") || it.contains("Watch Business News Live") })
    }

    @Test
    fun `narrator guidelines strip leaked system prompt instructions`() {
        val leaked = "Traditional industries remain anchors. Only for numbered lists (1., 2., 3.) or steps, use \"First,\" \"Second,\" or \"Finally.\" Do NOT add \"First,\" to ordinary paragraphs. Oil firms expand refining."
        val cleaned = io.github.pdftts.ai.NarratorGuidelines.cleanModelOutput(leaked)
        assertFalse(cleaned.contains("numbered lists", ignoreCase = true))
        assertFalse(cleaned.contains("Do NOT add", ignoreCase = true))
        assertTrue(cleaned.contains("Traditional industries remain anchors."))
        assertTrue(cleaned.contains("Oil firms expand refining."))
    }

    @Test
    fun `article extractor strips footnote superscripts Click here and References link tails`() {
        val html = """
            <html><body><article>
              <h1>From capacity creation to capability building</h1>
              <p>Steel manufacturers target 300 million tonnes<sup>3</sup> of capacity this decade.</p>
              <p>India's industrial investment cycle is turning more technology-intensive and diversified.</p>
              <p>Click here to view the report.</p>
              <p>References1.</p>
              <p>Link 12.</p>
              <p>Link 23.</p>
            </article></body></html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://m.economictimes.com/news/test-cap",
            "economictimes.com",
        )
        assertEquals(2, parsed.paragraphs.size)
        assertTrue(parsed.paragraphs[0].contains("300 million tonnes of capacity"))
        assertFalse(parsed.paragraphs[0].contains("tonnes3"))
        assertFalse(parsed.paragraphs.any { it.contains("Click here") || it.contains("References") || it.contains("Link 1") })
    }

    @Test
    fun `article extractor drops site-agnostic link-dense reference clusters without phrase matching`() {
        val html = """
            <html><body><article>
              <h1>Market Outlook Report</h1>
              <p>Domestic manufacturing continues to shift toward higher value-added precision engineering and electronics assembly.</p>
              <p>Long-term capital formation remains anchored by steady infrastructure upgrades and rising domestic demand.</p>
              <p>Policy continuity and stronger logistics networks are helping exporters compete more effectively across global markets.</p>
              <p>Investments in automation and supplier ecosystems are expected to support sustained productivity gains over the next decade.</p>
              <p>Notes 1. <a href="/1">Doc 1</a> 2. <a href="/2">Doc 2</a> 3. <a href="/3">Doc 3</a> 4. <a href="/4">Doc 4</a></p>
            </article></body></html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://example.org/report",
            "example.org",
        )
        assertEquals(4, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.contains("Doc 1") || it.contains("Doc 4") })
    }

    @Test
    fun `json-ld splitter cuts off glued References and numbered Link stubs cleanly`() {
        val body = "India's manufacturing cycle is diversifying into technology-intensive sectors across multiple states. " +
            "Held on 1st December 2026 in New Delhi, the second edition featured policymakers decoding growth.Click here to view the report.References1. Link 12. Link 23. Link 34. Link 45. Link 56. Link 67. Link 78. Link 89. Link 9"
        val paragraphs = ArticleExtractor.splitJsonLdBody(body)
        assertTrue(paragraphs.any { it.contains("technology-intensive sectors") })
        assertFalse(paragraphs.any { it.contains("Click here") || it.contains("References") || it.contains("Link 1") || it.contains("Link 9") })
    }

    @Test
    fun `extractor drops universal newsletter sign-ups social bios and early duplicate headings`() {
        val html = """
            <html><body><article>
              <h1>Why sleep shapes memory</h1>
              <p>The story so far: New research shows deep rest consolidates learning across motor and verbal tasks.</p>
              <h2>Why sleep shapes memory</h2>
              <p>Researchers tracked volunteers over six months and found steady recall improvements after consistent sleep.</p>
              <p>Short daytime naps also helped retain procedural steps without affecting nighttime rest quality.</p>
              <p>Overall, predictable bedtimes outperformed late-night cramming sessions across every tested group.</p>
              <p>He is @sampleauthor on Instagram and Threads and writes the Daily Science newsletter on Substack.</p>
              <p>For trusted insights on health and wellbeing, sign up to the Health Fix newsletter by our senior health correspondent.</p>
            </article></body></html>
        """.trimIndent()
        val parsed = ArticleExtractor.extractFromHtml(
            Jsoup.parse(html),
            "https://example.com/sleep-memory",
            "example.com",
        )
        assertEquals(4, parsed.paragraphs.size)
        assertFalse(parsed.paragraphs.any { it.equals("Why sleep shapes memory") })
        assertFalse(parsed.paragraphs.any { it.contains("@sampleauthor") || it.contains("sign up to the Health Fix newsletter") })
    }

    @Test
    fun `sentence segmenter balances splits to avoid tiny orphan tails while respecting max length`() {
        val overlong = "The sharp exchange between the Leader of the Opposition in the Lok Sabha and the Union Parliamentary Affairs Minister during the very heated debate in the House on Monday afternoon has brought an old ideological disagreement between the Congress party and the Rashtriya Swayamsevak Sangh (RSS) into focus."
        assertTrue("Expected >300 chars, got ${overlong.length}", overlong.length > SentenceSegmenter.MAX_SEGMENT_CHARS)
        val parts = SentenceSegmenter.split(overlong)
        assertEquals(2, parts.size)
        assertTrue(parts.all { it.length <= SentenceSegmenter.MAX_SEGMENT_CHARS })
        assertTrue("Expected balanced tail instead of '${parts.last()}'", parts.last().length > 40)
    }
}
