package vn.asis.core.brain

object SpeechText {
    private val markdownCharsRegex = Regex("[*_`#~]+")
    private val bulletPrefixRegex = Regex("(?m)^\\s*[-•+]\\s+")
    private val emojiAndSymbolRegex = Regex("[\\p{So}\\p{Cs}\\uFE0F\\u200D]+")
    private val multiSpaceRegex = Regex("\\s+")

    fun sanitize(text: String): String {
        return text
            .replace(bulletPrefixRegex, "")
            .replace(markdownCharsRegex, "")
            .replace(emojiAndSymbolRegex, " ")
            .replace("\n", " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }
}
