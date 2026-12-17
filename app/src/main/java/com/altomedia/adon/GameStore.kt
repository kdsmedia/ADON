package com.altomedia.adon

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/** Storage behind [GameStore]; kept tiny so the rules can be tested without an Android runtime. */
interface KeyValueStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
}

private class PrefsStore(context: Context) : KeyValueStore {
    private val prefs = context.applicationContext
        .getSharedPreferences("arena_profile", Context.MODE_PRIVATE)

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String) {
        prefs.edit { putString(key, value) }
    }
}

/**
 * Player progress for the native arena: XP, coins, daily streak, quests and personal records.
 * The profile is stored as one JSON blob so a save can never leave it half written.
 */
class GameStore(
    private val kv: KeyValueStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    constructor(context: Context) : this(PrefsStore(context))

    data class Rank(val minLevel: Int, val name: String, val icon: String)

    data class Quest(
        val id: String,
        val title: String,
        val desc: String,
        val target: Int,
        val xp: Int,
        val coins: Int,
    )

    data class QuestState(val quest: Quest, val progress: Int, val claimed: Boolean) {
        val done: Boolean get() = progress >= quest.target
    }

    data class Reward(val xp: Int, val coins: Int, val level: Int, val rank: Rank, val levelUp: Boolean)

    var xp = 0
        private set
    var coins = START_COINS
        private set
    var totalPlayed = 0
        private set
    var dailyStreak = 0
        private set
    var lastDaily = ""
        private set
    val gamesTried = mutableSetOf<String>()
    val claimed = mutableSetOf<String>()
    private val records = mutableMapOf<String, Float>()

    init {
        load()
    }

    val level: Int get() = xp / XP_PER_LEVEL + 1
    val levelXp: Int get() = xp % XP_PER_LEVEL
    val rank: Rank get() = RANKS.last { level >= it.minLevel }

    fun record(key: String): Float? = records[key]

    /** Returns true when the value beats the stored record. Lower is better for moves and time. */
    fun submitRecord(key: String, value: Float, lowerIsBetter: Boolean): Boolean {
        val old = records[key]
        if (old != null && (if (lowerIsBetter) value >= old else value <= old)) return false
        records[key] = value
        save()
        return true
    }

    fun recordGame(gameId: String, multiplier: Float): Reward {
        totalPlayed++
        gamesTried += gameId
        return grant((GAME_XP * multiplier).roundToInt(), (GAME_COINS * multiplier).roundToInt())
    }

    fun grant(xpGain: Int, coinGain: Int): Reward {
        val before = level
        xp += xpGain
        coins += coinGain
        save()
        return Reward(xpGain, coinGain, level, rank, level > before)
    }

    fun dailyAvailable(): Boolean = lastDaily != today()

    /** Null when today's bonus was already taken. */
    fun claimDaily(): Reward? {
        val today = today()
        if (lastDaily == today) return null
        dailyStreak = if (lastDaily == yesterday()) dailyStreak + 1 else 1
        lastDaily = today
        return grant(40 + minOf(dailyStreak * 10, 60), 30 + minOf(dailyStreak * 10, 70))
    }

    fun quests(): List<QuestState> = QUESTS.map { QuestState(it, progressOf(it.id), it.id in claimed) }

    /** Null when the quest is unknown, unfinished or already paid out. */
    fun claimQuest(id: String): Reward? {
        val quest = QUESTS.firstOrNull { it.id == id } ?: return null
        if (id in claimed || progressOf(id) < quest.target) return null
        claimed += id
        return grant(quest.xp, quest.coins)
    }

    private fun progressOf(id: String): Int = when (id) {
        "play_3", "play_10" -> totalPlayed
        "reach_lv3" -> level
        "variety_5" -> gamesTried.size
        else -> 0
    }

    private fun today(): String = dayKey(0)

    private fun yesterday(): String = dayKey(-1)

    private fun dayKey(offsetDays: Int): String = DAY_FORMAT.format(
        Calendar.getInstance().apply {
            timeInMillis = clock()
            add(Calendar.DAY_OF_YEAR, offsetDays)
        }.time,
    )

    private fun load() {
        val raw = kv.read(KEY) ?: return
        try {
            val json = JSONObject(raw)
            xp = json.optInt("xp")
            coins = json.optInt("coins", START_COINS)
            totalPlayed = json.optInt("played")
            dailyStreak = json.optInt("streak")
            lastDaily = json.optString("lastDaily")
            json.optJSONArray("tried")?.let { array ->
                for (index in 0 until array.length()) gamesTried += array.optString(index)
            }
            json.optJSONArray("claimed")?.let { array ->
                for (index in 0 until array.length()) claimed += array.optString(index)
            }
            json.optJSONObject("records")?.let { map ->
                map.keys().forEach { records[it] = map.optDouble(it).toFloat() }
            }
        } catch (e: Exception) {
            // A corrupted profile must not brick the arena, so fall back to a fresh one.
            xp = 0
            coins = START_COINS
        }
    }

    private fun save() {
        val json = JSONObject()
            .put("xp", xp)
            .put("coins", coins)
            .put("played", totalPlayed)
            .put("streak", dailyStreak)
            .put("lastDaily", lastDaily)
            .put("tried", JSONArray(gamesTried.toList()))
            .put("claimed", JSONArray(claimed.toList()))
            .put("records", JSONObject(records.mapValues { it.value.toDouble() }))
        kv.write(KEY, json.toString())
    }

    companion object {
        const val XP_PER_LEVEL = 100
        const val GAME_XP = 25
        const val GAME_COINS = 12
        private const val START_COINS = 50
        private const val KEY = "profile"

        private val DAY_FORMAT = SimpleDateFormat("yyyy-MM-dd", Locale.US)

        val RANKS = listOf(
            Rank(1, "Pemula Ceria", "🌱"),
            Rank(3, "Pelajar Cerdas", "📘"),
            Rank(5, "Pemikir Ulung", "💡"),
            Rank(8, "Ahli Strategi", "♟️"),
            Rank(12, "Master Asah Otak", "🧠"),
            Rank(18, "Grandmaster Legenda", "👑"),
        )

        val QUESTS = listOf(
            Quest("play_3", "Pemanasan Otak", "Mainkan 3 mini-game apa saja", 3, 40, 30),
            Quest("play_10", "Penggemar Sejati", "Mainkan 10 mini-game apa saja", 10, 100, 80),
            Quest("reach_lv3", "Naik Peringkat!", "Capai Level 3 pemain", 3, 80, 60),
            Quest("variety_5", "Penjelajah Game", "Coba 5 jenis game berbeda", 5, 120, 100),
        )
    }
}
