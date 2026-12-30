package com.bydmate.app.voice

import android.util.Log

sealed interface ParseResult {
    /** One utterance can run several dispatchable commands (both seats, the windows "кроме"
     *  one, "A и B"). Single-command callers keep using [command]. */
    data class Command(val commands: List<String>) : ParseResult {
        constructor(command: String) : this(listOf(command))
        val command: String? get() = commands.singleOrNull()
    }
    data class RelativeTemp(val sign: Int) : ParseResult
    data class Volume(val payload: String) : ParseResult
    /** A question answered from the car's readings; nothing is dispatched. */
    data class Ask(val question: VehicleQuestion) : ParseResult
    /** Yandex Music's personal mix, started like the agent's play_music with no query. */
    data object Music : ParseResult
    /** Open a navigation app, nothing routed: [app] is a RouteNavigatorUris id, null = the app
     *  chosen in «Навигатор для маршрутов». */
    data class Navigator(val app: String? = null) : ParseResult
    /** A route to the driver's Home or Work ([shortcut] "home" / "work"), as the agent routes «домой». */
    data class Navigate(val shortcut: String, val go: Boolean = true) : ParseResult
    data object Unrecognized : ParseResult
}

/**
 * Offline Russian and Latvian voice commands. A phrase runs only when it equals, word for word
 * after normalization, a phrase of a built-in dictionary ([VoiceDictionary]); Russian written in
 * Latin letters is read back as Russian first ([RussianTranslit]). "A и B" / "A а также B" / "A un B"
 * runs when every part is a dictionary command of its own; anything else is
 * [ParseResult.Unrecognized] and goes to the agent. Deterministic and pure.
 */
object NluParser {

    private const val TAG = "NluParser"

    // A corrupt resource must never surface as internal_error: a failed load is logged once
    // here (by "by lazy") and every phrase after it goes to the agent instead, same as one the
    // dictionary itself does not recognize.
    private val dictionary: VoiceDictionary? by lazy { load(VoiceDictionary.RESOURCE) }
    private val latvian: VoiceDictionary? by lazy { load(VoiceDictionary.LATVIAN_RESOURCE) }

    private val russianWords: RussianTranslit.Vocabulary by lazy {
        RussianTranslit.Vocabulary(dictionary?.vocabulary.orEmpty() + VoiceDictionary.FILLERS +
            VoiceNormalizer.NUMBER_WORDS.filter(RussianTranslit::hasCyrillic) + listOf("и", "а", "также"))
    }

    private fun load(resource: String): VoiceDictionary? {
        val start = System.currentTimeMillis()
        return runCatching { VoiceDictionary.load(resource) }
            .onSuccess {
                val ms = System.currentTimeMillis() - start
                Log.i(TAG, "dictionary loaded: $resource templates=${it.templateCount} keys=${it.keyCount} in $ms ms")
            }
            .onFailure { Log.e(TAG, "dictionary failed to load: $resource", it) }
            .getOrNull()
    }

    /** Load the dictionary ahead of the first command so it never waits on the parse, and log a
     *  self-test so a car log settles whether it loaded without waiting for a real command. */
    fun warmUp() {
        val dict = dictionary
        if (dict == null) {
            Log.w(TAG, "self-test: dictionary unavailable")
            return
        }
        val result = parse("закрой люк", dict)
        val summary = (result as? ParseResult.Command)?.commands?.joinToString(",") ?: result::class.simpleName
        Log.i(TAG, "self-test: закрой люк -> $summary")
        latvian
    }

    fun parse(text: String): ParseResult {
        if (!RussianTranslit.hasLatin(text)) return parse(text, dictionary)
        val local = latvian?.let { find(VoiceDictionary.words(text), it) }
        return local ?: fromLatin(text) ?: parse(text, dictionary)
    }

    /** The driver spoke Latvian: the first word is one of the Latvian dictionary's. */
    fun isLatvian(text: String): Boolean {
        val first = VoiceDictionary.words(text).firstOrNull() ?: return false
        return RussianTranslit.hasLatin(first) && latvian?.vocabulary?.contains(first) == true
    }

    /** Russian the recognizer wrote in Latin letters, when all its readings run the same thing. */
    private fun fromLatin(text: String): ParseResult? {
        val dict = dictionary ?: return null
        return russianWords.readings(VoiceNormalizer.tokens(text))
            .mapNotNull { find(VoiceDictionary.words(it.joinToString(" ")), dict) }
            .distinct()
            .singleOrNull()
    }

    private fun find(words: List<String>, dict: VoiceDictionary): ParseResult? =
        if (words.isEmpty()) null else dict.match(words) ?: compound(words, dict)

    /** [dict] is the loaded dictionary or null, exposed here so a failed load can be exercised
     *  without pointing [NluParser] at a broken resource. */
    internal fun parse(text: String, dict: VoiceDictionary?): ParseResult {
        if (dict == null) {
            // Logged per call on purpose: the load itself may have happened before a log
            // recording started, and this line is what tells a load failure from a miss.
            Log.w(TAG, "dictionary unavailable, phrase goes to the agent")
            return ParseResult.Unrecognized
        }
        val words = VoiceDictionary.words(text)
        if (words.isEmpty()) return ParseResult.Unrecognized
        val result = find(words, dict) ?: ParseResult.Unrecognized
        if (result is ParseResult.Unrecognized) Log.i(TAG, "no match: words=${words.joinToString(" ").take(80)}")
        return result
    }

    /** Every part between «и» / «а также» / "un" as its commands, or null when some part is not a
     *  command of its own (a step, the volume, a question and a verbless phrase never are). */
    private fun compound(words: List<String>, dictionary: VoiceDictionary): ParseResult? {
        val parts = split(words)
        if (parts.size < 2) return null
        val commands = parts.map { part ->
            (dictionary.match(part, inCompound = true) as? ParseResult.Command)?.commands ?: return null
        }
        return ParseResult.Command(commands.flatten())
    }

    private fun split(words: List<String>): List<List<String>> {
        val parts = mutableListOf(mutableListOf<String>())
        var i = 0
        while (i < words.size) {
            val also = words[i] == "а" && words.getOrNull(i + 1) == "также"
            if (words[i] == "и" || words[i] == "un" || also) parts.add(mutableListOf()) else parts.last().add(words[i])
            i += if (also) 2 else 1
        }
        return parts
    }
}
