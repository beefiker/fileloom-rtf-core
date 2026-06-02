package dev.jaeyoung.fileloom.rtf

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
    private val paragraphs = mutableListOf<RtfParagraph>()
    private val inlines = mutableListOf<RtfInline>()
    private val text = StringBuilder()
    private val stack = ArrayDeque<State>()

    private var state = State()
    private var index = 0
    private var outputChars = 0
    private var truncated = false
    private var pendingUnicodeFallbackSkips = 0
    private var unicodeFallbackSkipCount = 1
    private var expectIgnorableDestination = false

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
                pendingUnicodeFallbackSkips--
                index++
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
                    appendText(char.toString())
                    index++
                }
            }
        }

        flushParagraph()
        if (stack.isNotEmpty()) {
            addWarning(RtfParseWarningCode.UNBALANCED_GROUP, "RTF ended before all groups were closed.")
        }

        return RtfDocument(
            paragraphs = paragraphs.toList(),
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
            state = state.copy(skipText = true)
        }
    }

    private fun popState() {
        state = if (stack.isNotEmpty()) {
            stack.removeLast()
        } else {
            addWarning(RtfParseWarningCode.UNBALANCED_GROUP, "RTF contained an unmatched closing group.")
            State()
        }
        expectIgnorableDestination = false
    }

    private fun handleControl() {
        index++
        if (index >= input.length) return

        when (val marker = input[index]) {
            '\\', '{', '}' -> {
                appendText(marker.toString())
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
                appendText(" ")
                index++
                return
            }

            '-' -> {
                index++
                return
            }

            '_' -> {
                appendText("-")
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
            appendText(value.toChar().toString())
            index = hexEnd
        } else {
            index++
        }
    }

    private fun applyControlWord(word: String, parameter: Int?) {
        if (expectIgnorableDestination) {
            state = state.copy(skipText = true)
            expectIgnorableDestination = false
        }

        when (word) {
            "fonttbl",
            "colortbl",
            "stylesheet",
            "info",
            "pict",
            "object",
            "header",
            "footer",
            "footnote",
            "generator",
            -> {
                state = state.copy(skipText = true)
                return
            }
        }

        if (state.skipText) return

        when (word) {
            "par" -> flushParagraph()
            "line" -> appendText("\n")
            "tab" -> appendText("\t")
            "plain" -> replaceStyle(RtfTextStyle())
            "b" -> replaceStyle(state.style.copy(bold = parameter != 0))
            "i" -> replaceStyle(state.style.copy(italic = parameter != 0))
            "ul" -> replaceStyle(state.style.copy(underline = parameter != 0))
            "ulnone" -> replaceStyle(state.style.copy(underline = false))
            "strike" -> replaceStyle(state.style.copy(strikethrough = parameter != 0))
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

    private fun replaceStyle(style: RtfTextStyle) {
        flushInline()
        state = state.copy(style = style)
    }

    private fun appendText(value: String) {
        if (state.skipText || value.isEmpty() || outputChars >= limits.maxOutputChars) {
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

    private fun flushInline() {
        if (text.isEmpty()) return
        inlines.add(RtfInline(text = text.toString(), style = state.style))
        text.clear()
    }

    private fun flushParagraph() {
        flushInline()
        if (inlines.isEmpty()) return
        paragraphs.add(RtfParagraph(inlines = inlines.toList()))
        inlines.clear()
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
        val skipText: Boolean = false,
    )
}

private fun rtfUnicodeChar(value: Int): String {
    val codeUnit = if (value < 0) value + 65_536 else value
    return codeUnit.toChar().toString()
}
