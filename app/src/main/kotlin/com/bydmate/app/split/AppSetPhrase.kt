package com.bydmate.app.split

import com.bydmate.app.voice.RussianTranslit
import com.bydmate.app.voice.VoiceNormalizer
import com.bydmate.app.voice.VoicePhrase

/**
 * What an utterance says about the app sets, before any set is looked up. Words are compared by
 * [RussianTranslit.fold], so Russian written in Latin letters reads the same. Pure.
 */
internal sealed interface AppSetPhrase {
    /** «сплит», «открой разделение экрана»: the first set. */
    data object First : AppSetPhrase

    /** «открой разделение экрана 2», «второй комплект»: the set by its place in the list. */
    data class Number(val number: Int) : AppSetPhrase

    /** «сплит <название>», «открой комплект <название>»; [split] = the head was «сплит». */
    data class AfterHead(val name: List<String>, val split: Boolean) : AppSetPhrase

    /** «открой <что-то>»: a set only when its name says so. */
    data class AfterVerb(val name: List<String>) : AppSetPhrase

    companion object {
        private const val SPLIT_WORD = "сплит"

        private fun folded(vararg phrases: String): List<List<String>> =
            phrases.map { phrase -> VoiceNormalizer.tokens(phrase).map(RussianTranslit::fold) }

        private val VERBS = folded(
            "включи", "включить", "открой", "открыть", "откройте", "запусти", "запустить",
            "atver", "atvērt", "atveriet", "ieslēdz", "ieslēgt", "ieslēdziet", "palaid", "palaist", "palaidiet",
            "atvēra", // what Google writes down for «atver» (on-car, 2026-12-31)
        ).flatten().toSet()

        private val HEADS = folded(
            "разделение экрана", "разделения экрана", "раздели экран", "разделенный экран",
            "ekrāna sadalīšanu", "ekrāna sadalīšana", "ekrāna dalīšanu", "sadalīto ekrānu", "dalīto ekrānu",
            "sadali ekrānu",
        )

        /** Too general to name a set without a verb before them. */
        private val VERB_HEADS = folded("разделение", "комплект", "комплекта", "komplektu", "komplekta")

        private val NUMBER_WORDS = folded("номер", "под номером", "numur", "numuru", "ar numuru")

        private val ORDINALS: Map<String, Int> = listOf(
            "первый первое первую первая первого pirmo pirmais pirmā",
            "второй второе вторую вторая второго otro otrais otrā",
            "третий третье третью третья третьего trešo trešais trešā",
            "четвертый четвертое четвертую четвертая четвертого ceturto ceturtais ceturtā",
            "пятый пятое пятую пятая пятого piekto piektais piektā",
            "шестой шестое шестую шестая шестого sesto sestais sestā",
            "седьмой седьмое седьмую седьмая седьмого septīto septītais septītā",
            "восьмой восьмое восьмую восьмая восьмого astoto astotais astotā",
        ).flatMapIndexed { i, forms -> folded(forms).single().map { it to i + 1 } }.toMap()

        /** The words of [text] a set name is compared by. */
        fun words(text: String): List<String> = VoiceNormalizer.tokens(text).filterNot { it in VoicePhrase.FILLERS }

        /** Words that do not tell one name from another: «и» and «un» are the same joint, and the
         *  driver says «яндекс музыку» of a set named «музыка». */
        private val JOINTS = folded("и", "un", "яндекс", "yandex").flatten().toSet()

        /** Case endings, Russian and Latvian, as [RussianTranslit.fold] writes them. */
        private val ENDING = Regex("(ami|am|ah|em|av|as|es|is|[aeiu]+)$")
        private const val MIN_STEM = 4

        /**
         * [name] without case endings and joints: «музыки и навигации», «музыку и навигацию» and
         * «mūziku un navigāciju» are one name. Empty for a name of fewer than two such words: a
         * single one («музыку», «навигацию») is an app or a command far more often than a set.
         */
        fun stems(name: List<String>): List<String> =
            name.map(RussianTranslit::fold).filterNot { it in JOINTS }
                .map { word -> word.replace(ENDING, "").takeIf { it.length >= MIN_STEM } ?: word }
                .takeIf { it.size > 1 }.orEmpty()

        fun of(transcript: String): AppSetPhrase? {
            val heard = words(transcript)
            val said = heard.dropWhile { RussianTranslit.fold(it) in VERBS }
            if (said.isEmpty()) return null
            val hasVerb = said.size < heard.size
            ordinal(said.first())?.let { n ->
                if (said.size > 1 && headLength(said.drop(1), hasVerb) == said.size - 1) return Number(n)
            }
            val head = headLength(said, hasVerb)
            if (head == 0) return if (hasVerb) AfterVerb(said) else null
            val tail = said.drop(head)
            return if (tail.isEmpty()) First else number(tail)?.let { Number(it) } ?: AfterHead(tail, isSplit(said.first()))
        }

        /** How many first words of [words] name the split itself, or 0. */
        private fun headLength(words: List<String>, hasVerb: Boolean): Int {
            val keys = words.map(RussianTranslit::fold)
            val heads = if (hasVerb) HEADS + VERB_HEADS else HEADS
            return heads.firstOrNull { keys.take(it.size) == it }?.size ?: if (isSplit(words.first())) 1 else 0
        }

        /** «сплит» or a recognizer slip of one letter. */
        private fun isSplit(word: String): Boolean =
            AppSetStore.editDistance(RussianTranslit.fold(word), RussianTranslit.fold(SPLIT_WORD)) <= 1

        private fun ordinal(word: String): Int? = ORDINALS[RussianTranslit.fold(word)]

        private fun number(tail: List<String>): Int? {
            val keys = tail.map(RussianTranslit::fold)
            val skip = NUMBER_WORDS.firstOrNull { keys.take(it.size) == it }?.size ?: 0
            val word = VoiceNormalizer.digits(tail.drop(skip)).singleOrNull() ?: return null
            return VoiceNormalizer.number(word) ?: ordinal(word)
        }
    }
}
