package com.dawoyan.roomik.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What the resident needs; each runs down by [perMinute] points (of 100) and is filled by doing things. */
enum class Need(val hy: String, val icon: String, val perMinute: Double, val want: String) {
    HUNGER("Կշտություն", "🍽", 1.2, "Սոված եմ"),
    ENERGY("Եռանդ", "⚡", 0.5, "Հոգնել եմ"),
    HYGIENE("Մաքրություն", "🛁", 0.6, "Ուզում եմ լվացվել"),
    FUN("Զվարճանք", "🎈", 1.0, "Ձանձրանում եմ"),
    TIDY("Կարգ տանը", "🧹", 0.15, "Տանը փոշի կա"),
    NATURE("Բնություն", "🌳", 0.6, "Ուզում եմ բնության մեջ լինել"),
}

/** Things she can choose to do, with how much each fills (or drains) her needs. */
enum class Act(val id: String, val icon: String, val hy: String, val going: String, val gains: Map<Need, Double>) {
    EAT("eat", "🍽", "ուտել", "գնում եմ ուտելու", mapOf(Need.HUNGER to 45.0)),
    COOK("cook", "🥗", "ճաշ պատրաստել", "գնում եմ ճաշ պատրաստելու", mapOf(Need.HUNGER to 70.0, Need.FUN to 10.0)),
    SLEEP("sleep", "🛏", "քնել", "գնում եմ քնելու", mapOf(Need.ENERGY to 85.0)),
    WASH("wash", "🛁", "լվացվել", "գնում եմ լվացվելու", mapOf(Need.HYGIENE to 75.0)),
    CHANGE("change", "👗", "հագուստ փոխել", "գնում եմ հագուստս փոխելու", mapOf(Need.HYGIENE to 15.0, Need.FUN to 12.0)),
    VACUUM("vacuum", "🧹", "մաքրել տունը", "գնում եմ մաքրելու", mapOf(Need.TIDY to 95.0, Need.ENERGY to -10.0)),
    WATER("water", "💧", "ջրել ծառերը", "գնում եմ ջրելու", mapOf(Need.NATURE to 35.0)),
    HARVEST("harvest", "🧺", "բերք հավաքել", "գնում եմ բերքը հավաքելու", mapOf(Need.NATURE to 30.0, Need.FUN to 12.0)),
    DANCE("dance", "💃", "պարել", "միացնում եմ երաժշտությունը", mapOf(Need.FUN to 50.0, Need.ENERGY to -10.0)),
    REST("rest", "🛋", "հանգստանալ բազմոցին", "գնում եմ մի քիչ հանգստանալու", mapOf(Need.ENERGY to 25.0, Need.FUN to 8.0)),
    TV("tv", "📺", "հեռուստացույց դիտել", "գնում եմ հեռուստացույց դիտելու", mapOf(Need.FUN to 40.0, Need.ENERGY to 5.0)),
    STROLL("stroll", "🚶", "զբոսնել բակում", "գնում եմ զբոսնելու", mapOf(Need.NATURE to 30.0, Need.FUN to 15.0, Need.ENERGY to -5.0)),
    SWING("swing", "🎠", "ճոճվել", "գնում եմ ճոճվելու", mapOf(Need.FUN to 45.0, Need.NATURE to 15.0)),
    FEED_DOG("feed_dog", "🐕", "կերակրել շանը", "գնում եմ կերակրելու շանը", mapOf(Need.FUN to 20.0)),
    LAUNDRY("laundry", "🧺", "լվացք անել", "գնում եմ լվացք անելու", mapOf(Need.TIDY to 30.0, Need.HYGIENE to 15.0, Need.ENERGY to -5.0)),
    DISHES("dishes", "🍽", "ամաններ լվանալ", "գնում եմ ամանները լվանալու", mapOf(Need.TIDY to 25.0, Need.ENERGY to -3.0)),
    GYM("gym", "🏋️", "գնալ մարզասրահ", "գնում եմ մարզասրահ", mapOf(Need.FUN to 40.0, Need.ENERGY to -15.0, Need.HYGIENE to -25.0)),
    SHOP("shop", "🛒", "գնալ սուպերմարկետ", "գնում եմ սուպերմարկետ", mapOf(Need.FUN to 25.0, Need.HUNGER to 10.0));

    companion object { fun of(id: String): Act? = entries.firstOrNull { it.id == id } }
}

/** Part of the day, for learning what she likes when: night, morning, afternoon, evening. */
fun daySlot(hour: Int): Int = when (hour) { in 0..5 -> 0; in 6..11 -> 1; in 12..17 -> 2; else -> 3 }
val SLOT_HY = listOf("գիշերը", "առավոտյան", "ցերեկը", "երեկոյան")

/**
 * The resident's mind: needs that run down, an innate [taste] for each activity that she does not know at first,
 * and what she has [learned] from doing things — how much each activity at each part of the day made her happier.
 * She chooses by need, by what she learned, by how far it is, and sometimes just tries something.
 */
@Serializable
data class Mind(
    val needs: Map<Need, Double> = Need.entries.associateWith { 80.0 },
    val taste: Map<String, Double> = emptyMap(),
    /** Learned value of "act@slot", in mood points. */
    val learned: Map<String, Double> = emptyMap(),
    val counts: Map<String, Int> = emptyMap(),
    val updatedAt: Long = 0,
    val diary: List<String> = emptyList(),
    val thought: String = "",
) {
    val mood: Double get() = needs.values.average()
    fun need(n: Need) = needs[n] ?: 80.0
    fun value(act: Act, slot: Int) = learned["${act.id}@$slot"] ?: 0.0
    fun tries(act: Act, slot: Int) = counts["${act.id}@$slot"] ?: 0
    val experiences: Int get() = counts.values.sum()

    /** Needs run down for the time since [updatedAt]: while she lives in the 3D view; a pause counts as 5 minutes at most. */
    fun decayed(now: Long): Mind {
        if (updatedAt == 0L) return copy(updatedAt = now)
        val minutes = ((now - updatedAt) / 60000.0).coerceIn(0.0, 5.0)
        if (minutes < 0.05) return this
        return copy(needs = needs.mapValues { (n, v) -> (v - n.perMinute * minutes).coerceIn(0.0, 100.0) }, updatedAt = now)
    }

    /** How much doing [act] now is worth to her: needs it fills (urgent ones count more), what she learned, distance. */
    fun score(act: Act, hour: Int, distanceM: Double): Double {
        var s = 0.0
        for ((n, g) in act.gains) {
            val v = need(n)
            s += if (g > 0) min(g, 100 - v) * (1.0 + 5.0 * ((100 - v) / 100).pow(3)) / 2 else g * (1.0 - v / 100) * 1.5
        }
        val slot = daySlot(hour)
        // what she has learned she likes, trusted more the more she has tried it
        s += value(act, slot) * min(1.0, tries(act, slot) / 3.0) * 1.2
        // the body's clock: sleep belongs to the night, loud fun does not
        if (act == Act.SLEEP) s += if (slot == 0) 35.0 else if (need(Need.ENERGY) > 40) -25.0 else 0.0
        if (slot == 0 && act in setOf(Act.DANCE, Act.VACUUM, Act.TV, Act.SWING, Act.STROLL, Act.GYM, Act.SHOP, Act.LAUNDRY)) s -= 20.0
        return s - distanceM * 0.8
    }

    /** Picks one of [options] (activity → metres to it): mostly the best, sometimes another, now and then a new try. */
    fun choose(options: Map<Act, Double>, hour: Int, rnd: java.util.Random): Act? {
        if (options.isEmpty()) return null
        val slot = daySlot(hour)
        val untried = options.keys.filter { tries(it, slot) == 0 }
        val urgent = needs.values.minOrNull()?.let { it < 35 } ?: false
        if (!urgent && untried.isNotEmpty() && rnd.nextDouble() < 0.12) return untried[rnd.nextInt(untried.size)]
        val scored = options.map { (a, d) -> a to score(a, hour, d) }
        val best = scored.maxOf { it.second }
        if (best < 4) return null // nothing worth getting up for
        val weights = scored.map { (a, s) -> a to exp((s - best) / 6.0) }
        var r = rnd.nextDouble() * weights.sumOf { it.second }
        for ((a, w) in weights) { r -= w; if (r <= 0) return a }
        return weights.last().first
    }

    /** What she thinks as she goes to do [act]. */
    fun thoughtFor(act: Act, hour: Int): String {
        val slot = daySlot(hour)
        val reason = act.gains.filter { it.value > 0 }.keys.minByOrNull { need(it) }?.takeIf { need(it) < 55 }?.want
        val v = value(act, slot)
        val feeling = when {
            tries(act, slot) == 0 -> "Երբեք ${SLOT_HY[slot]} չեմ փորձել ${act.hy}, տեսնենք"
            v > 10 -> "Ինձ շատ է դուր գալիս ${SLOT_HY[slot]} ${act.hy}"
            v < -8 -> "Չեմ սիրում ${act.hy}, բայց պետք է"
            else -> null
        }
        val head = listOfNotNull(reason, feeling).joinToString(". ")
        return (if (head.isEmpty()) "" else "$head։ ") + act.going.replaceFirstChar { it.uppercase() } + "։"
    }

    /**
     * After doing [act]: needs filled, and the lesson — how much better she feels, coloured by her hidden taste
     * for it — mixed into what she knew about doing it at this part of the day.
     */
    fun after(act: Act, hour: Int, now: Long, rnd: java.util.Random): Pair<Mind, Double> {
        val before = mood
        val filled = needs.toMutableMap()
        for ((n, g) in act.gains) filled[n] = (need(n) + g).coerceIn(0.0, 100.0)
        val next = copy(needs = filled)
        val reward = (next.mood - before) + (taste[act.id] ?: 0.0) * 18 + rnd.nextGaussian() * 3
        val key = "${act.id}@${daySlot(hour)}"
        val n = (counts[key] ?: 0) + 1
        val rate = max(0.2, 1.0 / n)
        val old = learned[key] ?: 0.0
        val learnedNow = old + rate * (reward - old)
        val note = "${act.icon} ${SLOT_HY[daySlot(hour)]} ${act.hy}: " + when {
            reward > 12 -> "շատ լավ էր"
            reward > 3 -> "լավ էր"
            reward > -3 -> "սովորական"
            else -> "դուր չեկավ"
        }
        return next.copy(learned = learned + (key to learnedNow), counts = counts + (key to n), updatedAt = now,
            diary = (diary + note).takeLast(30)) to reward
    }

    /** Learned likes and dislikes, strongest first: activity, part of the day, value. */
    fun opinions(): List<Triple<Act, Int, Double>> = learned.mapNotNull { (k, v) ->
        val (id, slot) = k.split("@").let { it[0] to it.getOrNull(1)?.toIntOrNull() }
        val act = Act.of(id) ?: return@mapNotNull null
        if (slot == null || (counts[k] ?: 0) < 2) null else Triple(act, slot, v)
    }.sortedByDescending { kotlin.math.abs(it.third) }

    fun json(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        fun parse(text: String?): Mind? = try { text?.let { JSON.decodeFromString(serializer(), it) } } catch (_: Exception) { null }
        /** A new resident with her own hidden tastes: some things she will love, some she will not. */
        fun born(seed: Long, now: Long): Mind {
            val rnd = java.util.Random(seed)
            return Mind(taste = Act.entries.associate { it.id to (rnd.nextGaussian() * 0.55).coerceIn(-1.0, 1.0) }, updatedAt = now)
        }
    }
}
