package com.bydmate.app.voice

/**
 * Russian speech that Google wrote down in Latin letters («zakryt štorku»), read back as Russian.
 * [fold] gives one spelling to the Cyrillic and the Latin form of a word, so the two are compared
 * by it instead of being transliterated letter by letter. Pure.
 */
object RussianTranslit {

    private val LETTERS: Map<Char, String> = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "z",
        'з' to "z", 'и' to "i", 'й' to "i", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "a",
        'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "v", 'х' to "h", 'ц' to "c",
        'ч' to "c", 'ш' to "s", 'щ' to "sc", 'ъ' to "", 'ы' to "i", 'ь' to "", 'э' to "e", 'ю' to "u",
        'я' to "a", 'o' to "a", 'y' to "i", 'j' to "i", 'w' to "v", 'f' to "v", 'q' to "k", 'x' to "h",
    )
    private val DIGRAPHS = listOf("sh" to "s", "zh" to "z", "ch" to "c", "kh" to "h", "ts" to "c")
    private val REPEATED = Regex("(.)\\1+")
    private val GLIDE = Regex("i(?=[aeu])")
    private const val MAX_READINGS = 64

    /** [word] by its sound: script, soft signs, unstressed «о» and doubled letters do not count. */
    fun fold(word: String): String = fold(word, mergeO = true)

    /** With [mergeO] off «окно» and «окна» stay two words. */
    private fun fold(word: String, mergeO: Boolean): String {
        val mapped = VoiceNormalizer.plainLatin(word.lowercase()).map {
            if (!mergeO && it in "оo") "o" else LETTERS[it] ?: it.toString()
        }.joinToString("")
        val single = DIGRAPHS.fold(mapped) { text, (from, to) -> text.replace(from, to) }
        return single.replace(REPEATED, "$1").replace(GLIDE, "").replace(REPEATED, "$1")
    }

    fun hasLatin(text: String): Boolean =
        text.any { it.isLetter() && Character.UnicodeBlock.of(it) != Character.UnicodeBlock.CYRILLIC }

    fun hasCyrillic(text: String): Boolean =
        text.any { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.CYRILLIC }

    /** Known words by their [fold]. */
    class Vocabulary(words: Collection<String>) {
        private val byFold: Map<String, List<String>> = words.distinct().groupBy { fold(it) }

        /** The known words [token] may be: those with its own «о» and «а» when there are any. */
        private fun known(token: String): List<String>? {
            val alike = byFold[fold(token)] ?: return null
            val spelled = fold(token, mergeO = false)
            return alike.filter { fold(it, mergeO = false) == spelled }.ifEmpty { alike }
        }

        /**
         * Every way to read [tokens] as known words, or empty when one of them is not known or
         * there are too many ways. Numbers and words already in Cyrillic stay as they are.
         */
        fun readings(tokens: List<String>): List<List<String>> {
            var out = listOf(emptyList<String>())
            for (token in tokens) {
                val options = if (hasLatin(token)) known(token) ?: return emptyList() else listOf(token)
                out = out.flatMap { said -> options.map { said + it } }
                if (out.size > MAX_READINGS) return emptyList()
            }
            return out
        }
    }
}
