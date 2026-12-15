package vn.asis.core.brain

object SpeechText {
    private val markdownCharsRegex = Regex("[*_`#~]+")
    private val bulletPrefixRegex = Regex("(?m)^\\s*[-•+]\\s+")
    private val emojiAndSymbolRegex = Regex("[\\p{So}\\p{Cs}\\uFE0F\\u200D]+")
    private val multiSpaceRegex = Regex("\\s+")
    private val ABBREVIATIONS = setOf("tp", "mr", "mrs", "ms", "dr", "ts", "ths", "pgs", "gs", "vd", "stt", "tr")

    fun sanitize(text: String): String {
        return text
            .replace(bulletPrefixRegex, "")
            .replace(markdownCharsRegex, "")
            .replace(emojiAndSymbolRegex, " ")
            .replace("\n", " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    fun extractReadySentences(buffer: StringBuilder): List<String> {
        val ready = mutableListOf<String>()
        while (true) {
            var splitEnd = -1
            for (i in 0 until buffer.length) {
                val c = buffer[i]
                val next = if (i + 1 < buffer.length) buffer[i + 1] else null
                val hasWhitespaceAfter = next != null && next.isWhitespace()

                if (c == '\n') {
                    if (i >= 18) {
                        splitEnd = i + 1
                        break
                    }
                } else if ((c == '.' || c == '!' || c == '?' || c == '…' || c == ';') && hasWhitespaceAfter) {
                    val prev = if (i > 0) buffer[i - 1] else ' '
                    val isListNumber = c == '.' && prev.isDigit() && i < 4
                    val isAbbrev = c == '.' && isKnownAbbreviation(buffer, i)
                    if (!isListNumber && !isAbbrev && i >= 18) {
                        splitEnd = i + 1
                        break
                    }
                } else if (c == ',' && hasWhitespaceAfter && i >= 65) {
                    splitEnd = i + 1
                    break
                }
            }
            if (splitEnd <= 0) break
            val piece = sanitize(buffer.substring(0, splitEnd))
            buffer.delete(0, splitEnd)
            if (piece.isNotEmpty()) {
                ready += piece
            }
        }
        return ready
    }

    private fun isKnownAbbreviation(buffer: CharSequence, dotIndex: Int): Boolean {
        var start = dotIndex - 1
        while (start >= 0 && buffer[start].isLetter()) {
            start--
        }
        val tokenStart = start + 1
        if (tokenStart >= dotIndex) return false
        val word = buffer.subSequence(tokenStart, dotIndex).toString().lowercase()
        return word in ABBREVIATIONS
    }
}
