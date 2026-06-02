package dev.jaeyoung.fileloom.rtf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RtfParserTest {
    @Test
    fun extractsParagraphsTabsAndLineBreaks() {
        val document = RtfParser.parse(
            """{\rtf1\ansi Plain\par Second\tab Line\line End\par}"""
        )

        assertEquals("Plain\nSecond\tLine\nEnd", document.plainText)
        assertEquals(listOf("Plain", "Second\tLine\nEnd"), document.paragraphs.map { it.text })
        assertFalse(document.truncated)
    }

    @Test
    fun preservesBasicInlineStyles() {
        val document = RtfParser.parse(
            """{\rtf1\ansi Plain \b Bold\b0  \i Italic\i0  \ul Under\ulnone  \strike Gone\strike0\par}"""
        )

        val inlinesByText = document.paragraphs.single().inlines.associateBy { it.text.trim() }
        assertTrue(inlinesByText.getValue("Plain").style == RtfTextStyle())
        assertTrue(inlinesByText.getValue("Bold").style.bold)
        assertTrue(inlinesByText.getValue("Italic").style.italic)
        assertTrue(inlinesByText.getValue("Under").style.underline)
        assertTrue(inlinesByText.getValue("Gone").style.strikethrough)
    }

    @Test
    fun decodesUnicodeAndSkipsFallbackBytes() {
        val document = RtfParser.parse(
            """{\rtf1\ansi\uc1 Smart quote: \u8217? done\par}"""
        )

        assertEquals("Smart quote: \u2019 done", document.plainText)
    }

    @Test
    fun skipsMetadataAndBinaryDestinations() {
        val document = RtfParser.parse(
            """{\rtf1\ansi{\fonttbl{\f0 Arial;}}{\colortbl;\red255\green0\blue0;}{\*\generator test;}{\pict\pngblip abcdef}Visible\par}"""
        )

        assertEquals("Visible", document.plainText)
        assertEquals(emptyList(), document.warnings)
    }

    @Test
    fun enforcesOutputLimitWithWarning() {
        val document = RtfParser.parse(
            """{\rtf1\ansi abcdefghij\par}""",
            limits = RtfParseLimits(maxOutputChars = 5)
        )

        assertEquals("abcde", document.plainText)
        assertTrue(document.truncated)
        assertTrue(document.warnings.any { it.code == RtfParseWarningCode.OUTPUT_TRUNCATED })
    }
}
