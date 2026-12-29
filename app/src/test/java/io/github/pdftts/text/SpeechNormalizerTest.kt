package io.github.pdftts.text

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechNormalizerTest {

    @Test
    fun `expands abbreviations`() {
        assertEquals(
            "Doctor Smith and Mister Jones, for example, met in Figure 3.",
            SpeechNormalizer.normalize("Dr. Smith and Mr. Jones, e.g., met in Fig. 3."),
        )
    }

    @Test
    fun `removes citation markers and replaces urls`() {
        assertEquals(
            "As shown before, see link for details.",
            SpeechNormalizer.normalize("As shown before [12, 14], see https://example.com/a?b=c for details."),
        )
    }

    @Test
    fun `adds terminal punctuation to headings`() {
        assertEquals("Introduction.", SpeechNormalizer.normalize("Introduction"))
    }

    @Test
    fun `returns empty for unspeakable segments`() {
        assertEquals("", SpeechNormalizer.normalize(" • — . "))
    }

    @Test
    fun `ampersand and bullets`() {
        assertEquals("Salt and pepper.", SpeechNormalizer.normalize("• Salt & pepper"))
    }

    @Test
    fun `handles emails dashes trailing abbreviations and plain prose`() {
        assertEquals(
            "Contact team at example dot com, fast, apples, oranges, et cetera.",
            SpeechNormalizer.normalize("Contact team@example.com — fast , apples, oranges, etc."),
        )
        assertEquals(
            "The market rose steadily after the central bank kept rates unchanged.",
            SpeechNormalizer.normalize("The market rose steadily after the central bank kept rates unchanged."),
        )
    }

    @Test
    fun `speaks numeric en-dash and em-dash ranges naturally`() {
        assertEquals(
            "Use 2 to 4 GB of RAM for 10 to 15 minutes.",
            SpeechNormalizer.normalize("Use 2–4 GB of RAM for 10—15 minutes."),
        )
        assertEquals(
            "Temperatures fall by 6 to 8 degrees Celsius.",
            SpeechNormalizer.normalize("Temperatures fall by 6-8 degrees Celsius."),
        )
        assertEquals(
            "Capacity rises by 40 to 50 million tonnes.",
            SpeechNormalizer.normalize("Capacity rises by 40-50 million tonnes."),
        )
    }
}
