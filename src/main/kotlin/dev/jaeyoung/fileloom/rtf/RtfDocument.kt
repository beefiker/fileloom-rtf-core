package dev.jaeyoung.fileloom.rtf

data class RtfDocument(
    val paragraphs: List<RtfParagraph>,
    val warnings: List<RtfParseWarning> = emptyList(),
    val truncated: Boolean = false,
) {
    val plainText: String = paragraphs.joinToString("\n") { it.text }
}

data class RtfParagraph(
    val inlines: List<RtfInline>,
) {
    val text: String = inlines.joinToString(separator = "") { it.text }
}

data class RtfInline(
    val text: String,
    val style: RtfTextStyle = RtfTextStyle(),
)

data class RtfTextStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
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
