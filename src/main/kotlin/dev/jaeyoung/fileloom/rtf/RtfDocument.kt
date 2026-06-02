package dev.jaeyoung.fileloom.rtf

data class RtfDocument(
    val blocks: List<RtfBlock>,
    val warnings: List<RtfParseWarning> = emptyList(),
    val truncated: Boolean = false,
) {
    val paragraphs: List<RtfParagraph> = blocks.flatMap { block ->
        when (block) {
            is RtfParagraph -> listOf(block)
            is RtfTableRow -> block.cells.flatMap { it.paragraphs }
        }
    }
    val plainText: String = blocks.joinToString("\n") { it.plainText }
}

sealed interface RtfBlock {
    val plainText: String
}

data class RtfParagraph(
    val inlines: List<RtfInline>,
    val format: RtfParagraphFormat = RtfParagraphFormat(),
    val listMarker: String? = null,
) : RtfBlock {
    val bodyText: String = inlines.joinToString(separator = "") { it.text }
    val text: String = listMarker?.let { marker -> "$marker $bodyText" } ?: bodyText
    override val plainText: String = text
}

data class RtfTableRow(
    val cells: List<RtfTableCell>,
) : RtfBlock {
    override val plainText: String = cells.joinToString(separator = "\t") { it.plainText }
}

data class RtfTableCell(
    val paragraphs: List<RtfParagraph>,
) {
    val plainText: String = paragraphs.joinToString(separator = "\n") { it.text }
}

data class RtfInline(
    val text: String,
    val style: RtfTextStyle = RtfTextStyle(),
)

data class RtfParagraphFormat(
    val spacingBeforeTwips: Int = 0,
    val spacingAfterTwips: Int = 0,
    val leftIndentTwips: Int = 0,
    val firstLineIndentTwips: Int = 0,
    val lineSpacingTwips: Int = 0,
)

data class RtfTextStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val foregroundColor: RtfColor? = null,
)

data class RtfColor(
    val red: Int,
    val green: Int,
    val blue: Int,
)

data class RtfParseLimits(
    val maxInputChars: Int = 2_000_000,
    val maxOutputChars: Int = 1_000_000,
    val maxGroupDepth: Int = 512,
) {
    init {
        require(maxInputChars > 0) { "maxInputChars must be positive" }
        require(maxOutputChars > 0) { "maxOutputChars must be positive" }
        require(maxGroupDepth > 0) { "maxGroupDepth must be positive" }
    }
}

data class RtfParseWarning(
    val code: RtfParseWarningCode,
    val message: String,
)

enum class RtfParseWarningCode {
    INPUT_TRUNCATED,
    OUTPUT_TRUNCATED,
    GROUP_DEPTH_EXCEEDED,
    UNBALANCED_GROUP,
}
