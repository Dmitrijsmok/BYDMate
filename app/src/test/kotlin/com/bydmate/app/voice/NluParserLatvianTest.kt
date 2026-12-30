package com.bydmate.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Latvian dictionary, and Russian speech that Google wrote down in Latin letters. */
class NluParserLatvianTest {

    private fun commands(text: String): List<String>? = (NluParser.parse(text) as? ParseResult.Command)?.commands

    /** What the Russian phrase runs: the Latvian one must run exactly the same. */
    private fun assertSame(russian: String, vararg latvian: String) {
        val expected = NluParser.parse(russian)
        assertTrue("$russian is no command", expected != ParseResult.Unrecognized)
        latvian.forEach { assertEquals(it, expected, NluParser.parse(it)) }
    }

    @Test fun the_shade_is_never_the_sunroof() {
        for (phrase in listOf("Atver saules sargu", "atver saulessargu", "atver saules aizsargu", "atver aizkaru",
            "atver štorku", "atver jumta žalūziju", "atver lūkas aizkaru", "atver pilnībā saules sargu",
            "Lūdzu atver saules sargu")) {
            assertEquals(phrase, listOf("遮阳帘打开"), commands(phrase))
        }
        assertEquals(listOf("遮阳帘关闭"), commands("Aizver saules sargu"))
        assertEquals(listOf("天窗打开100"), commands("Atver lūku"))
        assertEquals(listOf("天窗打开0"), commands("Aizver lūku"))
    }

    @Test fun common_commands_run_what_the_russian_ones_run() {
        assertSame("открой окно", "atver logu", "Atver logu, lūdzu")
        assertSame("открой все окна", "atver visus logus", "atver logus")
        assertSame("закрой окна", "aizver logus")
        assertSame("открой окно пассажира", "atver pasažiera logu")
        assertSame("открой окно наполовину", "atver logu līdz pusei")
        assertSame("открой окно на 30 процентов", "atver logu uz 30 procentiem", "atver logu uz trīsdesmit procentiem")
        assertSame("открой люк и закрой окна", "atver lūku un aizver logus")
        assertSame("включи подогрев сиденья на три", "ieslēdz sēdekļa apsildi uz 3")
        assertSame("включи подогрев руля", "ieslēdz stūres apsildi")
        assertSame("включи кондиционер", "ieslēdz kondicionieri")
        assertSame("выключи кондиционер", "izslēdz kondicionieri")
        assertSame("открой багажник", "atver bagāžnieku")
        assertSame("громче", "skaļāk")
        assertSame("закрой машину", "aizslēdz mašīnu")
    }

    /** The Latvian examples of docs/VOICE_COMMANDS.md. */
    @Test fun every_documented_example_is_a_command() {
        for (phrase in listOf("atver logu", "aizver visus logus", "atver pasažiera logu", "atver logu līdz pusei",
            "atver logu uz 30 procentiem", "atver lūku", "aizver lūku", "paver lūku", "atver saules sargu",
            "aizver saules sargu", "atver aizkaru", "ieslēdz sēdekļa apsildi uz 3", "ieslēdz stūres apsildi",
            "ieslēdz spoguļu apsildi", "ieslēdz kondicionieri", "uzliec 22 grādus", "siltāk", "vēsāk", "skaļāk",
            "klusāk", "izslēdz skaņu", "atver bagāžnieku", "aizslēdz mašīnu", "atver navigāciju", "brauc mājās",
            "ieslēdz yandex mūziku")) {
            assertTrue(phrase, NluParser.parse(phrase) != ParseResult.Unrecognized)
        }
    }

    @Test fun diacritics_do_not_matter() {
        assertEquals(commands("aizver lūku"), commands("aizver luku"))
        assertEquals(commands("ieslēdz stūres apsildi"), commands("iesledz stures apsildi"))
    }

    @Test fun other_latvian_phrases_go_to_the_agent() {
        for (phrase in listOf("neatver logu", "vai logs ir atvērts", "kāds ir laiks", "atver kaut ko", "atver logu un")) {
            assertEquals(phrase, ParseResult.Unrecognized, NluParser.parse(phrase))
        }
    }

    @Test fun russian_in_latin_letters_runs_the_russian_command() {
        assertSame("закрыть шторку", "zakryt štorku", "zakryt' shtorku")
        assertSame("открой окно", "otkroj okno", "otkroi okno")
        assertSame("открой окна", "otkroj okna")
        assertSame("открой люк", "otkroj ljuk")
        assertEquals(ParseResult.Unrecognized, NluParser.parse("ne otkryvaj okno"))
    }

    @Test fun the_language_of_the_answer_follows_the_phrase() {
        assertTrue(NluParser.isLatvian("Atver saules sargu"))
        assertFalse(NluParser.isLatvian("открой шторку"))
        assertFalse(NluParser.isLatvian("zakryt štorku"))
    }

    @Test fun both_spellings_of_a_russian_word_fold_alike() {
        for ((cyrillic, latin) in listOf("штору" to "štoru", "закрыть" to "zakryt", "включи" to "vklyuchi",
            "музыка" to "muzyka", "навигация" to "navigacija", "экрана" to "ekrana")) {
            assertEquals(cyrillic, RussianTranslit.fold(cyrillic), RussianTranslit.fold(latin))
        }
    }
}
