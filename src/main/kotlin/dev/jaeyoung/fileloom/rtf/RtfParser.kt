package dev.jaeyoung.fileloom.rtf

import java.nio.charset.Charset

object RtfParser {
    fun parse(
        source: String,
        limits: RtfParseLimits = RtfParseLimits(),
    ): RtfDocument {
        return Parser(source, limits).parse()
    }
}

private class Parser(
    source: String,
    private val limits: RtfParseLimits,
) {
    private val input: String = source.take(limits.maxInputChars)
    private val warnings = mutableListOf<RtfParseWarning>()
    private val blocks = mutableListOf<RtfBlock>()
    private val inlines = mutableListOf<RtfInline>()
    private val text = StringBuilder()
    private val stack = ArrayDeque<State>()
    private val encodedBytes = mutableListOf<Byte>()
    private val markerText = StringBuilder()
    private val markerEncodedBytes = mutableListOf<Byte>()
    private val colorTable = mutableListOf<RtfColor?>()
    private val listDefinitions = mutableMapOf<Int, List<ListLevelDefinition>>()
    private val listOverrides = mutableMapOf<Int, Int>()
    private val listCounters = mutableMapOf<Int, MutableList<Int>>()
    private val rowCells = mutableListOf<RtfTableCell>()
    private val cellParagraphs = mutableListOf<RtfParagraph>()

    private var state = State()
    private var index = 0
    private var outputChars = 0
    private var truncated = false
    private var pendingUnicodeFallbackSkips = 0
    private var unicodeFallbackSkipCount = 1
    private var expectIgnorableDestination = false
    private var encodedCharset = windows1252()
    private var currentColor = ColorBuilder()
    private var currentListId: Int? = null
    private var currentListLevels = mutableListOf<ListLevelDefinition>()
    private var currentListLevel: ListLevelDefinition? = null
    private var currentOverrideListId: Int? = null
    private var currentOverrideNumber: Int? = null
    private var pendingExplicitListMarker: String? = null

    init {
        if (source.length > limits.maxInputChars) {
            addWarning(
                RtfParseWarningCode.INPUT_TRUNCATED,
                "RTF input was truncated at ${limits.maxInputChars} characters."
            )
        }
    }

    fun parse(): RtfDocument {
        while (index < input.length) {
            if (pendingUnicodeFallbackSkips > 0) {
                skipUnicodeFallbackUnit()
                continue
            }

            when (val char = input[index]) {
                '{' -> {
                    pushState()
                    index++
                }

                '}' -> {
                    popState()
                    index++
                }

                '\\' -> handleControl()
                '\r', '\n' -> index++
                else -> {
                    handlePlainCharacter(char)
                    index++
                }
            }
        }

        flushParagraph()
        flushTableRow()
        if (stack.isNotEmpty()) {
            addWarning(RtfParseWarningCode.UNBALANCED_GROUP, "RTF ended before all groups were closed.")
        }

        return RtfDocument(
            blocks = blocks.toList(),
            warnings = warnings.toList(),
            truncated = truncated,
        )
    }

    private fun pushState() {
        stack.addLast(state)
        if (stack.size > limits.maxGroupDepth) {
            addWarning(
                RtfParseWarningCode.GROUP_DEPTH_EXCEEDED,
                "RTF group depth exceeded ${limits.maxGroupDepth}; nested content was skipped."
            )
            state = state.copy(destination = Destination.SKIP)
        }
    }

    private fun popState() {
        val leaving = state
        val restored = if (stack.isNotEmpty()) {
            stack.removeLast()
        } else {
            addWarning(RtfParseWarningCode.UNBALANCED_GROUP, "RTF contained an unmatched closing group.")
            State()
        }
        state = restored
        handleDestinationExit(leaving, restored)
        expectIgnorableDestination = false
    }

    private fun handleDestinationExit(leaving: State, restored: State) {
        when {
            leaving.destination == Destination.COLOR_TABLE && restored.destination != Destination.COLOR_TABLE -> {
                finishColorIfNeeded()
            }

            leaving.destination == Destination.PNTEXT && restored.destination != Destination.PNTEXT -> {
                flushMarkerEncodedBytes()
                pendingExplicitListMarker = markerText.toString()
                    .replace('\t', ' ')
                    .trim()
                    .takeIf { it.isNotBlank() }
                markerText.clear()
            }

            leaving.destination == Destination.LIST_LEVEL && restored.destination == Destination.LIST -> {
                currentListLevel?.let { currentListLevels.add(it) }
                currentListLevel = null
            }

            leaving.destination == Destination.LIST && restored.destination == Destination.LIST_TABLE -> {
                currentListId?.let { listDefinitions[it] = currentListLevels.toList() }
                currentListId = null
                currentListLevels = mutableListOf()
            }

            leaving.destination == Destination.LIST_OVERRIDE && restored.destination == Destination.LIST_OVERRIDE_TABLE -> {
                val listId = currentOverrideListId
                val overrideNumber = currentOverrideNumber
                if (listId != null && overrideNumber != null) {
                    listOverrides[overrideNumber] = listId
                }
                currentOverrideListId = null
                currentOverrideNumber = null
            }
        }
    }

    private fun handlePlainCharacter(char: Char) {
        when (state.destination) {
            Destination.BODY -> appendText(char.toString())
            Destination.COLOR_TABLE -> if (char == ';') finishColor()
            Destination.PNTEXT -> appendMarkerText(char.toString())
            else -> Unit
        }
    }

    private fun handleControl() {
        index++
        if (index >= input.length) return

        when (val marker = input[index]) {
            '\\', '{', '}' -> {
                appendDestinationText(marker.toString())
                index++
                return
            }

            '\'' -> {
                handleHexEscape()
                return
            }

            '*' -> {
                expectIgnorableDestination = true
                index++
                return
            }

            '~' -> {
                appendDestinationText(" ")
                index++
                return
            }

            '-' -> {
                index++
                return
            }

            '_' -> {
                appendDestinationText("-")
                index++
                return
            }
        }

        if (!input[index].isLetter()) {
            index++
            return
        }

        val wordStart = index
        while (index < input.length && input[index].isLetter()) {
            index++
        }
        val word = input.substring(wordStart, index)

        val parameterStart = index
        if (index < input.length && (input[index] == '-' || input[index].isDigit())) {
            index++
            while (index < input.length && input[index].isDigit()) {
                index++
            }
        }
        val parameter = if (parameterStart == index) {
            null
        } else {
            input.substring(parameterStart, index).toIntOrNull()
        }

        if (index < input.length && input[index] == ' ') {
            index++
        }

        applyControlWord(word, parameter)
    }

    private fun handleHexEscape() {
        val hexStart = index + 1
        val hexEnd = (hexStart + 2).coerceAtMost(input.length)
        val value = input.substring(hexStart, hexEnd).takeIf { it.length == 2 }?.toIntOrNull(radix = 16)
        if (value != null) {
            when (state.destination) {
                Destination.BODY -> encodedBytes.add(value.toByte())
                Destination.PNTEXT -> markerEncodedBytes.add(value.toByte())
                else -> Unit
            }
            index = hexEnd
        } else {
            index++
        }
    }

    private fun applyControlWord(word: String, parameter: Int?) {
        if (expectIgnorableDestination) {
            state = state.copy(
                destination = when (word) {
                    "listtable" -> Destination.LIST_TABLE
                    "listoverridetable" -> Destination.LIST_OVERRIDE_TABLE
                    else -> Destination.SKIP
                }
            )
            expectIgnorableDestination = false
        }

        when (word) {
            "fonttbl",
            "stylesheet",
            "info",
            "pict",
            "object",
            "header",
            "footer",
            "footnote",
            "generator",
            "shp",
            -> {
                state = state.copy(destination = Destination.SKIP)
                return
            }

            "colortbl" -> {
                colorTable.clear()
                currentColor = ColorBuilder()
                state = state.copy(destination = Destination.COLOR_TABLE)
                return
            }

            "pntext" -> {
                markerText.clear()
                markerEncodedBytes.clear()
                state = state.copy(destination = Destination.PNTEXT)
                return
            }
        }

        if (handleDestinationControl(word, parameter)) return

        if (state.destination == Destination.PNTEXT) {
            applyMarkerControlWord(word, parameter)
            return
        }

        if (state.destination != Destination.BODY) return

        when (word) {
            "ansi" -> encodedCharset = windows1252()
            "ansicpg" -> encodedCharset = charsetForCodePage(parameter)
            "par" -> flushParagraph()
            "line" -> appendText("\n")
            "tab" -> appendText("\t")
            "cell" -> flushTableCell()
            "row" -> flushTableRow()
            "trowd" -> {
                flushTableRow()
                state = state.copy(inTable = true)
            }
            "intbl" -> state = state.copy(inTable = true)
            "pard" -> state = state.copy(
                paragraphFormat = RtfParagraphFormat(),
                listOverrideId = null,
                listLevel = 0,
                inTable = false,
            )
            "plain" -> replaceStyle(RtfTextStyle())
            "b" -> replaceStyle(state.style.copy(bold = parameter != 0))
            "i" -> replaceStyle(state.style.copy(italic = parameter != 0))
            "ul" -> replaceStyle(state.style.copy(underline = parameter != 0))
            "ulnone" -> replaceStyle(state.style.copy(underline = false))
            "strike" -> replaceStyle(state.style.copy(strikethrough = parameter != 0))
            "cf" -> replaceStyle(state.style.copy(foregroundColor = colorForIndex(parameter)))
            "sb" -> replaceParagraphFormat { it.copy(spacingBeforeTwips = parameter ?: 0) }
            "sa" -> replaceParagraphFormat { it.copy(spacingAfterTwips = parameter ?: 0) }
            "li" -> replaceParagraphFormat { it.copy(leftIndentTwips = parameter ?: 0) }
            "fi" -> replaceParagraphFormat { it.copy(firstLineIndentTwips = parameter ?: 0) }
            "sl" -> replaceParagraphFormat { it.copy(lineSpacingTwips = parameter ?: 0) }
            "ls" -> state = state.copy(listOverrideId = parameter)
            "ilvl" -> state = state.copy(listLevel = (parameter ?: 0).coerceAtLeast(0))
            "uc" -> if (parameter != null && parameter >= 0) {
                unicodeFallbackSkipCount = parameter
            }
            "u" -> if (parameter != null) {
                appendText(rtfUnicodeChar(parameter))
                pendingUnicodeFallbackSkips = unicodeFallbackSkipCount
            }
            "emdash" -> appendText("\u2014")
            "endash" -> appendText("\u2013")
            "lquote" -> appendText("\u2018")
            "rquote" -> appendText("\u2019")
            "ldblquote" -> appendText("\u201c")
            "rdblquote" -> appendText("\u201d")
            "bullet" -> appendText("\u2022")
        }
    }

    private fun handleDestinationControl(word: String, parameter: Int?): Boolean {
        return when (state.destination) {
            Destination.COLOR_TABLE -> {
                when (word) {
                    "red" -> currentColor = currentColor.copy(red = parameter ?: 0)
                    "green" -> currentColor = currentColor.copy(green = parameter ?: 0)
                    "blue" -> currentColor = currentColor.copy(blue = parameter ?: 0)
                }
                true
            }

            Destination.LIST_TABLE -> {
                if (word == "list") {
                    currentListId = null
                    currentListLevels = mutableListOf()
                    state = state.copy(destination = Destination.LIST)
                }
                true
            }

            Destination.LIST -> {
                when (word) {
                    "listid" -> currentListId = parameter
                    "listlevel" -> {
                        currentListLevel = ListLevelDefinition()
                        state = state.copy(destination = Destination.LIST_LEVEL)
                    }
                }
                true
            }

            Destination.LIST_LEVEL -> {
                currentListLevel = when (word) {
                    "levelnfc" -> currentListLevel?.copy(numberingFormat = parameter ?: 0)
                    "levelstartat" -> currentListLevel?.copy(startAt = parameter ?: 1)
                    "li" -> currentListLevel?.copy(leftIndentTwips = parameter ?: 0)
                    "fi" -> currentListLevel?.copy(firstLineIndentTwips = parameter ?: 0)
                    else -> currentListLevel
                }
                true
            }

            Destination.LIST_OVERRIDE_TABLE -> {
                if (word == "listoverride") {
                    currentOverrideListId = null
                    currentOverrideNumber = null
                    state = state.copy(destination = Destination.LIST_OVERRIDE)
                }
                true
            }

            Destination.LIST_OVERRIDE -> {
                when (word) {
                    "listid" -> currentOverrideListId = parameter
                    "ls" -> currentOverrideNumber = parameter
                }
                true
            }

            else -> false
        }
    }

    private fun applyMarkerControlWord(word: String, parameter: Int?) {
        when (word) {
            "ansi" -> encodedCharset = windows1252()
            "ansicpg" -> encodedCharset = charsetForCodePage(parameter)
            "tab" -> appendMarkerText("\t")
            "bullet" -> appendMarkerText("\u2022")
            "uc" -> if (parameter != null && parameter >= 0) {
                unicodeFallbackSkipCount = parameter
            }
            "u" -> if (parameter != null) {
                appendMarkerText(rtfUnicodeChar(parameter))
                pendingUnicodeFallbackSkips = unicodeFallbackSkipCount
            }
        }
    }

    private fun replaceStyle(style: RtfTextStyle) {
        flushEncodedBytes()
        flushInline()
        state = state.copy(style = style)
    }

    private fun replaceParagraphFormat(update: (RtfParagraphFormat) -> RtfParagraphFormat) {
        state = state.copy(paragraphFormat = update(state.paragraphFormat))
    }

    private fun appendDestinationText(value: String) {
        when (state.destination) {
            Destination.BODY -> appendText(value)
            Destination.PNTEXT -> appendMarkerText(value)
            else -> Unit
        }
    }

    private fun appendText(value: String) {
        flushEncodedBytes()
        appendRawText(value)
    }

    private fun appendRawText(value: String) {
        if (value.isEmpty() || outputChars >= limits.maxOutputChars) {
            if (value.isNotEmpty() && outputChars >= limits.maxOutputChars) markOutputTruncated()
            return
        }

        val remaining = limits.maxOutputChars - outputChars
        val accepted = value.take(remaining)
        text.append(accepted)
        outputChars += accepted.length
        if (accepted.length < value.length) {
            markOutputTruncated()
        }
    }

    private fun appendMarkerText(value: String) {
        flushMarkerEncodedBytes()
        markerText.append(value)
    }

    private fun flushEncodedBytes() {
        if (encodedBytes.isEmpty()) return
        appendRawText(decodeBytes(encodedBytes))
        encodedBytes.clear()
    }

    private fun flushMarkerEncodedBytes() {
        if (markerEncodedBytes.isEmpty()) return
        markerText.append(decodeBytes(markerEncodedBytes))
        markerEncodedBytes.clear()
    }

    private fun decodeBytes(bytes: List<Byte>): String {
        return bytes.toByteArray().toString(encodedCharset)
    }

    private fun flushInline() {
        flushEncodedBytes()
        if (text.isEmpty()) return
        inlines.add(RtfInline(text = text.toString(), style = state.style))
        text.clear()
    }

    private fun flushParagraph() {
        flushInline()
        if (inlines.isEmpty()) return
        val levelDefinition = currentListLevelDefinition()
        val paragraph = RtfParagraph(
            inlines = inlines.toList(),
            format = formatForParagraph(levelDefinition),
            listMarker = consumeListMarker(levelDefinition),
        )
        if (state.inTable) {
            cellParagraphs.add(paragraph)
        } else {
            blocks.add(paragraph)
        }
        inlines.clear()
    }

    private fun flushTableCell() {
        flushParagraph()
        if (cellParagraphs.isEmpty()) {
            rowCells.add(RtfTableCell(emptyList()))
        } else {
            rowCells.add(RtfTableCell(cellParagraphs.toList()))
            cellParagraphs.clear()
        }
        state = state.copy(inTable = true)
    }

    private fun flushTableRow() {
        flushInline()
        if (inlines.isNotEmpty() || cellParagraphs.isNotEmpty()) {
            flushTableCell()
        }
        if (rowCells.isNotEmpty()) {
            blocks.add(RtfTableRow(cells = rowCells.toList()))
            rowCells.clear()
        }
        cellParagraphs.clear()
    }

    private fun formatForParagraph(levelDefinition: ListLevelDefinition?): RtfParagraphFormat {
        val format = state.paragraphFormat
        return if (state.listOverrideId != null && levelDefinition != null) {
            format.copy(
                leftIndentTwips = format.leftIndentTwips.takeIf { it != 0 } ?: levelDefinition.leftIndentTwips,
                firstLineIndentTwips = format.firstLineIndentTwips.takeIf { it != 0 }
                    ?: levelDefinition.firstLineIndentTwips,
            )
        } else {
            format
        }
    }

    private fun currentListLevelDefinition(): ListLevelDefinition? {
        val overrideId = state.listOverrideId ?: return null
        val listId = listOverrides[overrideId] ?: overrideId
        return listDefinitions[listId]?.getOrNull(state.listLevel)
    }

    private fun consumeListMarker(levelDefinition: ListLevelDefinition?): String? {
        pendingExplicitListMarker?.let { marker ->
            pendingExplicitListMarker = null
            updateListCounters(levelDefinition)
            return marker
        }

        val overrideId = state.listOverrideId ?: return null
        val level = state.listLevel.coerceIn(0, 8)
        val definition = levelDefinition ?: ListLevelDefinition()
        val counters = updateListCounters(definition)
        return if (definition.numberingFormat == RtfNumberingFormat.BULLET) {
            "\u2022"
        } else {
            (0..level).joinToString(".") { index ->
                val levelFormat = currentDefinitionForLevel(index)?.numberingFormat ?: definition.numberingFormat
                formatCounter(counters[index], levelFormat)
            } + "."
        }
    }

    private fun updateListCounters(levelDefinition: ListLevelDefinition?): MutableList<Int> {
        val overrideId = state.listOverrideId ?: 0
        val level = state.listLevel.coerceIn(0, 8)
        val counters = listCounters.getOrPut(overrideId) { MutableList(9) { 0 } }
        for (index in 0 until level) {
            if (counters[index] == 0) {
                counters[index] = currentDefinitionForLevel(index)?.startAt ?: 1
            }
        }
        counters[level] = if (counters[level] == 0) {
            levelDefinition?.startAt ?: 1
        } else {
            counters[level] + 1
        }
        for (index in level + 1 until counters.size) {
            counters[index] = 0
        }
        return counters
    }

    private fun currentDefinitionForLevel(level: Int): ListLevelDefinition? {
        val overrideId = state.listOverrideId ?: return null
        val listId = listOverrides[overrideId] ?: overrideId
        return listDefinitions[listId]?.getOrNull(level)
    }

    private fun colorForIndex(index: Int?): RtfColor? {
        return index?.takeIf { it > 0 }?.let { colorTable.getOrNull(it) }
    }

    private fun finishColorIfNeeded() {
        if (currentColor.hasAnyComponent) finishColor()
    }

    private fun finishColor() {
        colorTable.add(currentColor.toColorOrNull())
        currentColor = ColorBuilder()
    }

    private fun skipUnicodeFallbackUnit() {
        if (input[index] == '\\' && index + 3 < input.length && input[index + 1] == '\'') {
            index += 4
        } else {
            index++
        }
        pendingUnicodeFallbackSkips--
    }

    private fun markOutputTruncated() {
        if (truncated) return
        truncated = true
        addWarning(
            RtfParseWarningCode.OUTPUT_TRUNCATED,
            "RTF output was truncated at ${limits.maxOutputChars} characters."
        )
    }

    private fun addWarning(code: RtfParseWarningCode, message: String) {
        if (warnings.none { it.code == code }) {
            warnings.add(RtfParseWarning(code = code, message = message))
        }
    }

    private data class State(
        val style: RtfTextStyle = RtfTextStyle(),
        val paragraphFormat: RtfParagraphFormat = RtfParagraphFormat(),
        val destination: Destination = Destination.BODY,
        val listOverrideId: Int? = null,
        val listLevel: Int = 0,
        val inTable: Boolean = false,
    )
}

private enum class Destination {
    BODY,
    SKIP,
    COLOR_TABLE,
    LIST_TABLE,
    LIST,
    LIST_LEVEL,
    LIST_OVERRIDE_TABLE,
    LIST_OVERRIDE,
    PNTEXT,
}

private data class ColorBuilder(
    val red: Int? = null,
    val green: Int? = null,
    val blue: Int? = null,
) {
    val hasAnyComponent: Boolean = red != null || green != null || blue != null

    fun toColorOrNull(): RtfColor? {
        if (!hasAnyComponent) return null
        return RtfColor(
            red = (red ?: 0).coerceIn(0, 255),
            green = (green ?: 0).coerceIn(0, 255),
            blue = (blue ?: 0).coerceIn(0, 255),
        )
    }
}

private data class ListLevelDefinition(
    val numberingFormat: Int = RtfNumberingFormat.DECIMAL,
    val startAt: Int = 1,
    val leftIndentTwips: Int = 0,
    val firstLineIndentTwips: Int = 0,
)

private object RtfNumberingFormat {
    const val DECIMAL = 0
    const val UPPER_ROMAN = 1
    const val LOWER_ROMAN = 2
    const val UPPER_LETTER = 3
    const val LOWER_LETTER = 4
    const val BULLET = 23
}

private fun formatCounter(value: Int, numberingFormat: Int): String {
    return when (numberingFormat) {
        RtfNumberingFormat.UPPER_ROMAN -> romanNumeral(value).uppercase()
        RtfNumberingFormat.LOWER_ROMAN -> romanNumeral(value).lowercase()
        RtfNumberingFormat.UPPER_LETTER -> alphaCounter(value).uppercase()
        RtfNumberingFormat.LOWER_LETTER -> alphaCounter(value).lowercase()
        else -> value.toString()
    }
}

private fun alphaCounter(value: Int): String {
    if (value <= 0) return value.toString()
    var number = value
    val result = StringBuilder()
    while (number > 0) {
        number--
        result.insert(0, ('a'.code + (number % 26)).toChar())
        number /= 26
    }
    return result.toString()
}

private fun romanNumeral(value: Int): String {
    if (value <= 0 || value > 3999) return value.toString()
    var number = value
    val result = StringBuilder()
    val symbols = listOf(
        1000 to "m",
        900 to "cm",
        500 to "d",
        400 to "cd",
        100 to "c",
        90 to "xc",
        50 to "l",
        40 to "xl",
        10 to "x",
        9 to "ix",
        5 to "v",
        4 to "iv",
        1 to "i",
    )
    for ((amount, symbol) in symbols) {
        while (number >= amount) {
            result.append(symbol)
            number -= amount
        }
    }
    return result.toString()
}

private fun charsetForCodePage(codePage: Int?): Charset {
    return when (codePage) {
        null -> windows1252()
        437 -> Charset.forName("IBM437")
        932 -> Charset.forName("Shift_JIS")
        936 -> Charset.forName("GBK")
        949 -> Charset.forName("EUC-KR")
        950 -> Charset.forName("Big5")
        1250 -> Charset.forName("windows-1250")
        1251 -> Charset.forName("windows-1251")
        1252 -> windows1252()
        1253 -> Charset.forName("windows-1253")
        1254 -> Charset.forName("windows-1254")
        1255 -> Charset.forName("windows-1255")
        1256 -> Charset.forName("windows-1256")
        1257 -> Charset.forName("windows-1257")
        1258 -> Charset.forName("windows-1258")
        else -> runCatching { Charset.forName("windows-$codePage") }.getOrElse { windows1252() }
    }
}

private fun windows1252(): Charset = Charset.forName("windows-1252")

private fun rtfUnicodeChar(value: Int): String {
    val codeUnit = if (value < 0) value + 65_536 else value
    return codeUnit.toChar().toString()
}
