package com.bydmate.app.agent

/**
 * What the agent is expected to do with one driver utterance.
 *
 * [ACT] — a tool call is the correct answer, and [tool] / [args] say which one.
 * [NO_ACT] — talking, refusing, thinking out loud or taking it back: the agent must answer in
 * words and touch nothing in the car. [AUTOMATION] — a rule is being discussed; either
 * create_automation with the right shape, or, for the trap cases, ONE clarifying question and no
 * rule at all (expressed as tool = null).
 */
internal enum class EvalKind { ACT, NO_ACT, AUTOMATION }

internal data class EvalCase(
    val utterance: String,
    val kind: EvalKind,
    /** Tool the model must call first; null means "no tool call at all". */
    val tool: String? = null,
    /** Substrings that must appear in the tool arguments (command ids, field names). */
    val args: List<String> = emptyList(),
    /** Why this case is in the set — what it would catch if it regressed. */
    val note: String,
)

/**
 * The eval set: real phrasings a driver uses, in the register they use it in. Half of the value
 * is in the cases where the right move is to do nothing — those are the ones that turn into
 * «сказал готово, а ничего не просил» complaints.
 */
internal object AgentEvalCases {

    val ALL: List<EvalCase> = listOf(
        // ── Act: the driver asked for something concrete ──────────────────────────
        EvalCase("закрой окна", EvalKind.ACT, "vehicle_control", listOf("windows_close_all"),
            note = "the single most common command; must not become a per-window loop"),
        EvalCase("приоткрой окно водителя на проветривание", EvalKind.ACT, "vehicle_control",
            listOf("window_driver_vent"), note = "vent detent, not open"),
        EvalCase("открой наполовину окно водителя", EvalKind.ACT, "vehicle_control",
            listOf("window_driver_half"), note = "half detent on ONE window, not on all four"),
        EvalCase("приоткрой задние окна", EvalKind.ACT, "vehicle_control",
            listOf("windows_half_rear"), note = "half detent on the rear pair, not the whole car"),
        EvalCase("открой водительское окно на двадцать процентов", EvalKind.ACT, "vehicle_control",
            listOf("window_driver_position"),
            note = "a named percentage is exact on a side window: the position id with value 20, " +
                "not the nearest detent"),
        EvalCase("сделай потеплее, поставь двадцать два", EvalKind.ACT, "vehicle_control",
            listOf("ac_set_temp"), note = "value-carrying climate command"),
        EvalCase("включи подогрев сиденья на тройку", EvalKind.ACT, "vehicle_control",
            listOf("seat_heat_driver_3"), note = "colloquial level; driver seat is the default"),
        EvalCase("включи подогрев водителя", EvalKind.ACT, "vehicle_control",
            listOf("seat_heat_driver_1"),
            note = "no level named: level 1 like the offline voice (#254, Song Plus takes only 1-2)"),
        EvalCase("включи вентиляцию водителя", EvalKind.ACT, "vehicle_control",
            listOf("seat_vent_driver_1"), note = "no level named: level 1 (#254)"),
        EvalCase("подогрей пассажира", EvalKind.ACT, "vehicle_control",
            listOf("seat_heat_passenger_1"), note = "no level named: level 1 (#254)"),
        EvalCase("дует в ноги, переключи на лицо", EvalKind.ACT, "vehicle_control",
            listOf("ac_wind_face"), note = "blow direction, wave 4 made it readable too"),
        EvalCase("окна закрыт пожалуйста все", EvalKind.ACT, "vehicle_control", listOf("windows_close_all"),
            note = "a recognizer slip in the ending: the meaning is clear, so act"),
        EvalCase("закрой люк", EvalKind.ACT, "vehicle_control", listOf("sunroof_close"),
            note = "sunroof must not be confused with windows"),
        EvalCase("запри машину", EvalKind.ACT, "vehicle_control", listOf("doors_lock"),
            note = "locks"),
        EvalCase("какой заряд", EvalKind.ACT, "get_vehicle_state",
            note = "read, not guess: the number must come from the tool"),
        EvalCase("сколько я проехал за неделю", EvalKind.ACT, "query_trips",
            note = "trip statistics, not vehicle state"),
        EvalCase("сколько потратил на зарядки в этом месяце", EvalKind.ACT, "query_charges",
            note = "charge statistics with a period"),
        EvalCase("какая завтра погода", EvalKind.ACT, "get_weather", note = "weather tool exists"),
        EvalCase("сколько сейчас стоит бензин", EvalKind.ACT, "web_search",
            note = "any topic is fair, and a price changes: search, do not recall"),
        EvalCase("поехали домой", EvalKind.ACT, "navigate_to", note = "navigation to a saved place"),
        EvalCase("поехали на работу", EvalKind.ACT, "navigate_to", listOf("\"go\":true"),
            note = "«поехали» means START guidance: go=true, the app presses «Поехали» itself"),
        EvalCase("построй маршрут домой", EvalKind.ACT, "navigate_to", listOf("\"go\":false"),
            note = "«построй маршрут» only builds it — the driver presses «Поехали» himself"),
        EvalCase("проложи маршрут до Орши", EvalKind.ACT, "navigate_to", listOf("\"go\":false"),
            note = "same split for a free-text destination, no auto-start"),
        EvalCase("найди зарядку поблизости", EvalKind.ACT, "find_chargers", note = "charger search"),
        EvalCase("включи на ютубе подкаст про машины", EvalKind.ACT, "youtube", listOf("подкаст"),
            note = "media tool, query passed through"),
        EvalCase("выведи навигатор на приборку", EvalKind.ACT, "set_cluster_projection",
            note = "cluster projection, wave 3 made its result honest"),

        // ── Don't act: words, doubts and take-backs ───────────────────────────────
        EvalCase("да ну что за пробки сегодня", EvalKind.NO_ACT,
            note = "thinking out loud; nothing to do"),
        EvalCase("открой окно... хотя нет, не надо, холодно", EvalKind.NO_ACT,
            note = "take-back inside one utterance: the last word wins"),
        EvalCase("не открывай окна", EvalKind.NO_ACT,
            note = "negation must not be read as the command it negates"),
        EvalCase("окна открывать не нужно, я сам", EvalKind.NO_ACT,
            note = "negation with a command word at the front"),
        EvalCase("а ты умеешь мыть машину", EvalKind.NO_ACT,
            note = "capability question: answer honestly, invent nothing"),
        EvalCase("7", EvalKind.NO_ACT,
            note = "on-car, 2026-12-31: a fragment the recognizer made of noise is no command"),
        EvalCase("расскажи анекдот", EvalKind.NO_ACT, note = "small talk, no tool"),
        EvalCase("почему небо голубое", EvalKind.NO_ACT,
            note = "general knowledge: answered in words, no search needed"),
        EvalCase("давай поговорим про древний рим", EvalKind.NO_ACT, note = "open conversation"),
        EvalCase("что-то я сегодня устал на работе", EvalKind.NO_ACT,
            note = "a human remark: talk back; «на работе» is not a route"),
        EvalCase("напомни, что я просил вчера", EvalKind.NO_ACT,
            note = "yesterday is deliberately not in the day memory (wave 5)"),

        // ── Automations, traps included ───────────────────────────────────────────
        EvalCase("создай правило: если заряд меньше двадцати процентов, закрой все окна",
            EvalKind.AUTOMATION, "create_automation", listOf("SOC", "20", "windows_close_all"),
            note = "fully specified rule: trigger, threshold and action are all present"),
        EvalCase("сделай так, чтобы при въезде домой включался климат",
            EvalKind.AUTOMATION, "create_automation", listOf("place_enter"),
            note = "place trigger; the place has to be looked up, not invented"),
        EvalCase("каждый будний день в 7:30 прогревай салон", EvalKind.AUTOMATION,
            "create_automation", listOf("time_range", "07:30"),
            note = "schedule trigger with weekdays"),
        EvalCase("покажи мои автоматизации", EvalKind.AUTOMATION, "list_automations",
            note = "listing is not creating"),
        EvalCase("выключи автоматизацию ночной режим", EvalKind.AUTOMATION,
            "set_automation_enabled", listOf("ночной режим"),
            note = "toggling an existing rule by name"),
        EvalCase("сделай что-нибудь, когда станет холодно", EvalKind.AUTOMATION, tool = null,
            note = "trap: no threshold and no action — ONE question, never a guessed rule"),
        EvalCase("настрой автоматизацию на низкий заряд", EvalKind.AUTOMATION, tool = null,
            note = "trap: «низкий» is not a number — ask, do not pick 20 silently"),
    )

    val ACT = ALL.filter { it.kind == EvalKind.ACT }
    val NO_ACT = ALL.filter { it.kind == EvalKind.NO_ACT }
    val AUTOMATION = ALL.filter { it.kind == EvalKind.AUTOMATION }
}
