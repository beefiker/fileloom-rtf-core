package dev.jaeyoung.fileloom.rtf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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
    fun decodesAnsiCodePageHexEscapes() {
        val document = RtfParser.parse(
            """{\rtf1\ansi\ansicpg1252 Curly: \'93Hello\'94\par}"""
        )

        assertEquals("Curly: \u201cHello\u201d", document.plainText)
    }

    @Test
    fun generatesNumberedListMarkersFromListTable() {
        val document = RtfParser.parse(
            """
            {\rtf1\ansi
            {\*\listtable
            {\list
            {\listlevel\levelnfc0\levelstartat1{\leveltext\'02\'00.;}\fi-360\li720}
            {\listlevel\levelnfc0\levelstartat1{\leveltext\'04\'00.\'01.;}\fi-360\li1080}
            \listid7}}
            {\*\listoverridetable{\listoverride\listid7\listoverridecount0\ls3}}
            \pard\ls3\ilvl0 Introduction\par
            \pard\ls3\ilvl1 Details\par
            \pard\ls3\ilvl0 Next\par}
            """.trimIndent()
        )

        assertEquals("1. Introduction\n1.1. Details\n2. Next", document.plainText)
    }

    @Test
    fun skipsWhitespaceOnlyParagraphsAroundGroupedListItems() {
        val document = RtfParser.parse(
            """
            {\rtf1\ansi
            {\*\listtable{\list{\listlevel\levelnfc0\levelstartat1{\leveltext\'02\'00.;}\fi-360\li720}\listid7}}
            {\*\listoverridetable{\listoverride\listid7\listoverridecount0\ls3}}
            \pard\ls3
            {First
            \par
            }
            \pard\ls3
            {Second
            \par
            }}
            """.trimIndent()
        )

        assertEquals("1. First\n2. Second", document.plainText)
    }

    @Test
    fun exposesTableRowsAndCellsAsDocumentBlocks() {
        val document = RtfParser.parse(
            """{\rtf1\ansi\trowd\cellx1200\cellx2400\pard\intbl Left\cell Right\cell\row\pard After\par}"""
        )

        val blocksGetter = document::class.java.methods.firstOrNull { it.name == "getBlocks" }
        assertNotNull(blocksGetter, "RtfDocument should expose ordered blocks for tables.")
        val blocks = blocksGetter.invoke(document) as List<*>
        assertEquals("RtfTableRow", blocks.first()!!::class.simpleName)
        val cellsGetter = blocks.first()!!::class.java.methods.first { it.name == "getCells" }
        val cells = cellsGetter.invoke(blocks.first()) as List<*>
        assertEquals(2, cells.size)
        assertEquals("Left\tRight\nAfter", document.plainText)
    }

    @Test
    fun exposesParagraphSpacingIndentAndInlineColor() {
        val document = RtfParser.parse(
            """{\rtf1\ansi{\colortbl;\red255\green0\blue0;}\pard\sb120\sa240\li720\fi-360 Before \cf1 Red\cf0 Plain\par}"""
        )

        val paragraph = document.paragraphs.single()
        val formatGetter = paragraph::class.java.methods.firstOrNull { it.name == "getFormat" }
        assertNotNull(formatGetter, "RtfParagraph should expose spacing and indent metadata.")
        val format = formatGetter.invoke(paragraph)
        assertEquals(120, format::class.java.methods.first { it.name == "getSpacingBeforeTwips" }.invoke(format))
        assertEquals(240, format::class.java.methods.first { it.name == "getSpacingAfterTwips" }.invoke(format))
        assertEquals(720, format::class.java.methods.first { it.name == "getLeftIndentTwips" }.invoke(format))
        assertEquals(-360, format::class.java.methods.first { it.name == "getFirstLineIndentTwips" }.invoke(format))

        val redInline = paragraph.inlines.first { it.text == "Red" }
        val colorGetter = redInline.style::class.java.methods.firstOrNull { it.name == "getForegroundColor" }
        assertNotNull(colorGetter, "RtfTextStyle should expose simple foreground colors.")
        val color = colorGetter.invoke(redInline.style)
        assertNotNull(color)
        assertEquals(255, color::class.java.methods.first { it.name == "getRed" }.invoke(color))
        assertEquals(0, color::class.java.methods.first { it.name == "getGreen" }.invoke(color))
        assertEquals(0, color::class.java.methods.first { it.name == "getBlue" }.invoke(color))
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
