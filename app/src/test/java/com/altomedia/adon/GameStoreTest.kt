package com.altomedia.adon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar

class GameStoreTest {

    private class MemoryStore : KeyValueStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) {
            values[key] = value
        }
    }

    private lateinit var kv: MemoryStore
    private var now = 0L

    @Before
    fun setUp() {
        kv = MemoryStore()
        now = Calendar.getInstance().apply {
            set(2026, Calendar.JANUARY, 10, 9, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun store() = GameStore(kv) { now }

    private fun plusDays(days: Int) {
        now += days * 24L * 60 * 60 * 1000
    }

    @Test
    fun `a hundred xp raises the level`() {
        val store = store()
        assertEquals(1, store.level)
        assertEquals(0, store.levelXp)
        val reward = store.grant(GameStore.XP_PER_LEVEL, 0)
        assertTrue(reward.levelUp)
        assertEquals(2, store.level)
        assertEquals(0, store.levelXp)
        assertEquals(GameStore.RANKS.first(), store.rank)
    }

    @Test
    fun `the rank follows the level ladder`() {
        val store = store()
        store.grant(0, 0)
        assertEquals("Pemula Ceria", store.rank.name)
        store.grant(200, 0)
        assertEquals(3, store.level)
        assertEquals("Pelajar Cerdas", store.rank.name)
        store.grant(1700, 0)
        assertEquals("Grandmaster Legenda", store.rank.name)
    }

    @Test
    fun `finishing a game pays xp and coins`() {
        val store = store()
        val coins = store.coins
        val reward = store.recordGame("memory", 1.5f)
        assertEquals(38, reward.xp)
        assertEquals(coins + 18, store.coins)
        assertEquals(1, store.totalPlayed)
        assertTrue(store.gamesTried.contains("memory"))
    }

    @Test
    fun `the daily bonus can be taken once a day`() {
        val store = store()
        assertTrue(store.dailyAvailable())
        val first = store.claimDaily()
        assertNotNull(first)
        assertEquals(1, store.dailyStreak)
        assertFalse(store.dailyAvailable())
        assertNull(store.claimDaily())
    }

    @Test
    fun `the streak grows on consecutive days and resets after a gap`() {
        val store = store()
        store.claimDaily()
        plusDays(1)
        store.claimDaily()
        assertEquals(2, store.dailyStreak)
        plusDays(1)
        store.claimDaily()
        assertEquals(3, store.dailyStreak)
        plusDays(5)
        store.claimDaily()
        assertEquals(1, store.dailyStreak)
    }

    @Test
    fun `a longer streak pays more coins`() {
        val store = store()
        val firstCoins = store.claimDaily()!!.coins
        plusDays(1)
        val secondCoins = store.claimDaily()!!.coins
        assertTrue(secondCoins > firstCoins)
    }

    @Test
    fun `a quest pays out only once it is finished`() {
        val store = store()
        assertNull(store.claimQuest("play_3"))
        repeat(3) { store.recordGame("memory", 1f) }
        val reward = store.claimQuest("play_3")
        assertNotNull(reward)
        assertEquals(40, reward?.xp)
        assertNull(store.claimQuest("play_3"))
    }

    @Test
    fun `the variety quest counts distinct games`() {
        val store = store()
        listOf("memory", "memory", "seq", "math", "rps").forEach { store.recordGame(it, 1f) }
        assertEquals(4, store.gamesTried.size)
        val state = store.quests().first { it.quest.id == "variety_5" }
        assertEquals(4, state.progress)
        assertFalse(state.done)
        store.recordGame("whack", 1f)
        assertTrue(store.quests().first { it.quest.id == "variety_5" }.done)
    }

    @Test
    fun `records keep the best value in both directions`() {
        val store = store()
        assertTrue(store.submitRecord("best_memory", 20f, lowerIsBetter = true))
        assertTrue(store.submitRecord("best_memory", 18f, lowerIsBetter = true))
        assertFalse(store.submitRecord("best_memory", 25f, lowerIsBetter = true))
        assertEquals(18f, store.record("best_memory"))

        assertTrue(store.submitRecord("best_math", 5f, lowerIsBetter = false))
        assertFalse(store.submitRecord("best_math", 4f, lowerIsBetter = false))
        assertEquals(5f, store.record("best_math"))
    }

    @Test
    fun `progress survives a new store instance`() {
        store().apply {
            recordGame("seq", 1f)
            claimDaily()
            submitRecord("best_seq", 7f, lowerIsBetter = false)
        }
        val again = store()
        assertEquals(1, again.totalPlayed)
        assertEquals(1, again.dailyStreak)
        assertTrue(again.gamesTried.contains("seq"))
        assertEquals(7f, again.record("best_seq"))
        assertEquals(75, again.xp) // 25 from the game plus 50 from the first daily bonus
    }

    @Test
    fun `a corrupted profile falls back to a fresh one`() {
        kv.write("profile", "{not json")
        val store = store()
        assertEquals(0, store.xp)
        assertEquals(50, store.coins)
        assertEquals(1, store.level)
    }
}
