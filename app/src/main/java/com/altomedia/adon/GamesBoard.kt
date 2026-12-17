package com.altomedia.adon

import android.annotation.SuppressLint
import android.media.AudioManager
import android.media.ToneGenerator
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Board games: the player reads a fixed grid and has no clock pressure except where noted.
 * Every rule mirrors the previous web version so existing records stay comparable.
 */
private const val CARD_FACE_TOP = 0xFF10B981.toInt()
private const val CARD_FACE_BOTTOM = 0xFF0F766E.toInt()

@SuppressLint("SetTextI18n")
class MemoryGame(screen: GameScreen) : MiniGame(screen) {

    private class Card(val view: TextView, val emoji: String) {
        var faceUp = false
        var matched = false
    }

    override val spec = GameSpecs.MEMORY

    private val cards = mutableListOf<Card>()
    private var moves = 0
    private var pairs = 0
    private var lock = false
    private val movesView = Arena.label(ctx, "0", 18f, Arena.EMERALD, true)
    private val pairsView = Arena.label(ctx, "0 / 8", 18f, Arena.TEAL, true)

    override fun build(): View = page {
        addView(statRow(statChip("LANGKAH", movesView), statChip("PASANGAN", pairsView)))
        val grid = GridLayout(ctx).apply {
            columnCount = 4
            rowCount = 4
        }
        val deck = (EMOJIS + EMOJIS).shuffled()
        deck.forEachIndexed { index, emoji ->
            val view = Arena.label(ctx, "?", 26f, 0xCCFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = Arena.gradient(CARD_FACE_TOP, CARD_FACE_BOTTOM, 18)
            }
            val card = Card(view, emoji)
            view.setOnClickListener { flip(card) }
            grid.addView(
                view,
                GridLayout.LayoutParams(GridLayout.spec(index / 4), GridLayout.spec(index % 4, 1f)).apply {
                    width = 0
                    height = Arena.dp(74)
                    setMargins(Arena.dp(4), Arena.dp(4), Arena.dp(4), Arena.dp(4))
                },
            )
            cards += card
        }
        addView(grid)
    }

    private fun flip(card: Card) {
        if (lock || card.matched || card.faceUp) return
        card.faceUp = true
        card.view.text = card.emoji
        card.view.background = Arena.fill(Arena.CARD_DEEP, 18, spec.accent, 2)
        val open = cards.filter { it.faceUp && !it.matched }
        if (open.size < 2) return

        moves++
        movesView.text = moves.toString()
        val first = open[0]
        val second = open[1]
        if (first.emoji == second.emoji) {
            first.matched = true
            second.matched = true
            pairs++
            pairsView.text = "$pairs / 8"
            listOf(first, second).forEach {
                it.view.background = Arena.gradient(CARD_FACE_TOP, CARD_FACE_BOTTOM, 18)
                it.view.alpha = 0.55f
            }
            if (pairs == EMOJIS.size) {
                record(moves.toFloat())
                ui.postDelayed({
                    finish(
                        "🎉",
                        "Ingatan Tajam!",
                        "Kamu menemukan semua pasangan dalam $moves langkah.",
                        if (moves <= 14) 1.5f else 1f,
                    )
                }, 400)
            }
        } else {
            lock = true
            ui.postDelayed({
                listOf(first, second).forEach {
                    it.faceUp = false
                    it.view.text = "?"
                    it.view.background = Arena.gradient(CARD_FACE_TOP, CARD_FACE_BOTTOM, 18)
                }
                lock = false
            }, 750)
        }
    }

    private companion object {
        val EMOJIS = listOf("🐶", "🦊", "🐼", "🐸", "🦁", "🐙", "🦄", "🐝")
    }
}

@SuppressLint("SetTextI18n")
class Puzzle15Game(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.PUZZLE15

    private val board = IntArray(16)
    private val tiles = mutableListOf<TextView>()
    private var moves = 0
    private val movesView = Arena.label(ctx, "0", 18f, Arena.PURPLE, true)

    override fun build(): View = page {
        addView(statRow(statChip("LANGKAH", movesView)))
        val grid = GridLayout(ctx).apply {
            columnCount = 4
            rowCount = 4
        }
        repeat(16) { index ->
            val tile = Arena.label(ctx, "", 22f, Arena.TEXT, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { move(index) }
            }
            grid.addView(
                tile,
                GridLayout.LayoutParams(GridLayout.spec(index / 4), GridLayout.spec(index % 4, 1f)).apply {
                    width = 0
                    height = Arena.dp(76)
                    setMargins(Arena.dp(3), Arena.dp(3), Arena.dp(3), Arena.dp(3))
                },
            )
            tiles += tile
        }
        addView(grid)
        addView(
            Arena.label(ctx, "Ketuk kotak di samping ruang kosong untuk menggesernya.", 12f, Arena.MUTED).apply {
                setPadding(0, Arena.dp(12), 0, 0)
            },
        )
        shuffle()
        render()
    }

    /** Shuffles with legal moves only, so the puzzle is always solvable. */
    private fun shuffle() {
        board.indices.forEach { board[it] = it + 1 }
        board[15] = 0
        var empty = 15
        var previous = -1
        repeat(120) {
            val options = neighbours(empty).filter { it != previous }
            val pick = options.random()
            board[empty] = board[pick]
            board[pick] = 0
            previous = empty
            empty = pick
        }
        moves = 0
        movesView.text = "0"
    }

    private fun neighbours(index: Int): List<Int> {
        val row = index / 4
        val col = index % 4
        val result = mutableListOf<Int>()
        if (row > 0) result += index - 4
        if (row < 3) result += index + 4
        if (col > 0) result += index - 1
        if (col < 3) result += index + 1
        return result
    }

    private fun move(index: Int) {
        val empty = board.indexOf(0)
        if (index !in neighbours(empty)) return
        board[empty] = board[index]
        board[index] = 0
        moves++
        movesView.text = moves.toString()
        render()
        if ((0 until 15).all { board[it] == it + 1 }) {
            record(moves.toFloat())
            ui.postDelayed({
                finish(
                    "🧩",
                    "Teka-Teki Terpecahkan!",
                    "Luar biasa! Kamu menyusun angka 1-15 dalam $moves langkah.",
                    1.6f,
                )
            }, 250)
        }
    }

    private fun render() {
        board.forEachIndexed { index, value ->
            val tile = tiles[index]
            tile.text = if (value == 0) "" else value.toString()
            tile.background = when {
                value == 0 -> Arena.fill(0x33000000, 18)
                value == index + 1 -> Arena.gradient(Arena.EMERALD, 0xFF0F766E.toInt(), 18)
                else -> Arena.gradient(Arena.PURPLE, 0xFF4C1D95.toInt(), 18)
            }
            tile.setTextColor(if (value != 0 && value == index + 1) Arena.INK else Arena.TEXT)
        }
    }
}

@SuppressLint("SetTextI18n")
class WordGame(screen: GameScreen) : MiniGame(screen) {

    private class Letter(val char: Char) {
        var used = false
    }

    override val spec = GameSpecs.WORD

    private var word = ""
    private val pool = mutableListOf<Letter>()
    private val slots = mutableListOf<Char>()
    private var score = 0
    private val scoreView = Arena.label(ctx, "0", 18f, Arena.ROSE, true)
    private val hintView = Arena.label(ctx, "", 14f, Arena.TEXT).apply {
        setPadding(0, Arena.dp(10), 0, 0)
    }
    private val slotsRow = Arena.row(ctx).apply { gravity = Gravity.CENTER }
    private val poolRow = Arena.row(ctx).apply { gravity = Gravity.CENTER }
    private var locked = false

    override fun build(): View = page {
        addView(statRow(statChip("KATA BENAR", scoreView)))
        addView(heading("PETUNJUK"))
        addView(card().apply { addView(hintView) })
        addView(slotsRow.apply { setPadding(0, Arena.dp(18), 0, Arena.dp(10)) })
        addView(poolRow.apply { setPadding(0, Arena.dp(6), 0, Arena.dp(14)) })
        val actions = Arena.row(ctx).apply {
            addView(
                Arena.button(ctx, "Hapus", Arena.CARD_DEEP, Arena.TEXT, 14f).apply {
                    setOnClickListener { clear() }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                Arena.button(ctx, "Lewati Kata", Arena.CARD_DEEP, Arena.TEXT, 14f).apply {
                    setOnClickListener { nextWord() }
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = Arena.dp(10) }
                },
            )
        }
        addView(actions)
        nextWord()
    }

    private fun nextWord() {
        locked = false
        slots.clear()
        val next = BANK.random().let { if (it.first == word) BANK.random() else it }
        word = next.first
        hintView.text = next.second
        pool.clear()
        word.forEach { pool += Letter(it) }
        pool.shuffle()
        render()
    }

    private fun render() {
        slotsRow.removeAllViews()
        word.indices.forEach { index ->
            val letter = slots.getOrNull(index)
            slotsRow.addView(
                Arena.label(ctx, letter?.toString() ?: "", 20f, if (letter != null) Arena.TEXT else Arena.MUTED, true).apply {
                    gravity = Gravity.CENTER
                    background = if (letter != null) {
                        Arena.fill(Arena.ROSE, 12)
                    } else {
                        Arena.fill(Arena.CARD_DEEP, 12, Arena.LINE, 1)
                    }
                    layoutParams = LinearLayout.LayoutParams(Arena.dp(34), Arena.dp(44)).apply {
                        marginEnd = Arena.dp(4)
                    }
                },
            )
        }
        poolRow.removeAllViews()
        pool.forEach { letter ->
            val button = Arena.label(ctx, letter.char.toString(), 18f, Arena.TEXT, true).apply {
                gravity = Gravity.CENTER
                isClickable = !letter.used
                alpha = if (letter.used) 0.35f else 1f
                background = Arena.fill(if (letter.used) Arena.CARD else 0xFF334155.toInt(), 12)
                setOnClickListener { pick(letter) }
                layoutParams = LinearLayout.LayoutParams(Arena.dp(34), Arena.dp(44)).apply {
                    marginEnd = Arena.dp(4)
                }
            }
            poolRow.addView(button)
        }
    }

    private fun pick(letter: Letter) {
        if (locked || letter.used || slots.size >= word.length) return
        letter.used = true
        slots += letter.char
        render()
        if (slots.size == word.length) check()
    }

    private fun check() {
        if (slots.joinToString("") == word) {
            locked = true
            score++
            scoreView.text = score.toString()
            record(score.toFloat())
            if (score % 3 == 0) award(1.2f)
            ui.postDelayed({ nextWord() }, 550)
        } else {
            locked = true
            ui.postDelayed({
                clear()
                locked = false
            }, 500)
        }
    }

    private fun clear() {
        slots.clear()
        pool.forEach { it.used = false }
        render()
    }

    private companion object {
        val BANK = listOf(
            "KUCING" to "Hewan peliharaan berbulu yang suka mengeong",
            "PELANGI" to "Lengkungan warna-warni di langit setelah hujan",
            "SEPEDA" to "Kendaraan roda dua yang dikayuh dengan kaki",
            "MATAHARI" to "Bintang pusat tata surya yang bersinar di siang hari",
            "SEKOLAH" to "Tempat siswa belajar bersama guru",
            "KELINCI" to "Hewan bertelinga panjang yang suka melompat",
            "PESAWAT" to "Transportasi udara yang memiliki sayap",
            "SEMANGKA" to "Buah besar berkulit hijau dengan daging merah manis",
            "KOMPUTER" to "Perangkat elektronik untuk mengetik dan bekerja",
            "BINTANG" to "Benda langit yang berkelip di malam hari",
            "GAJAH" to "Hewan darat bertubuh besar dan berbelalai panjang",
            "PERAHU" to "Kendaraan yang mengapung dan berlayar di atas air",
        )
    }
}

@SuppressLint("SetTextI18n")
class Speed16Game(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.SPEED16

    private var target = 1
    private var startedAt = 0L
    private val targetView = Arena.label(ctx, "1", 18f, Arena.CYAN, true)
    private val timeView = Arena.label(ctx, "0.0 dtk", 18f, Arena.TEXT, true)
    private val buttons = mutableListOf<TextView>()

    override fun build(): View = page {
        addView(statRow(statChip("CARI ANGKA", targetView), statChip("WAKTU", timeView)))
        val grid = GridLayout(ctx).apply {
            columnCount = 4
            rowCount = 4
        }
        (1..16).shuffled().forEachIndexed { index, number ->
            val button = Arena.label(ctx, number.toString(), 22f, Arena.TEXT, true).apply {
                gravity = Gravity.CENTER
                background = Arena.fill(0xFF334155.toInt(), 16)
                isClickable = true
                setOnClickListener { tap(number, this) }
            }
            grid.addView(
                button,
                GridLayout.LayoutParams(GridLayout.spec(index / 4), GridLayout.spec(index % 4, 1f)).apply {
                    width = 0
                    height = Arena.dp(74)
                    setMargins(Arena.dp(4), Arena.dp(4), Arena.dp(4), Arena.dp(4))
                },
            )
            buttons += button
        }
        addView(grid)
        startClock()
    }

    private fun startClock() {
        target = 1
        targetView.text = "1"
        startedAt = System.currentTimeMillis()
        val tick = object : Runnable {
            override fun run() {
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000f
                timeView.text = String.format(Locale.US, "%.1f dtk", elapsed)
                ui.postDelayed(this, 100)
            }
        }
        ui.post(tick)
    }

    private fun tap(number: Int, button: TextView) {
        if (number != target) {
            screen.toast("Cari angka $target dulu")
            return
        }
        button.alpha = 0.3f
        button.isClickable = false
        button.background = Arena.fill(0x3322D3EE, 16, 0x5522D3EE, 1)
        target++
        if (target > 16) {
            val elapsed = (System.currentTimeMillis() - startedAt) / 1000f
            record(elapsed)
            finish(
                "⚡",
                "Mata Elang!",
                String.format(Locale.US, "Kamu mengetuk angka 1-16 dalam waktu %.1f detik!", elapsed),
                if (elapsed < 15f) 1.5f else 1f,
            )
        } else {
            targetView.text = target.toString()
        }
    }
}

@SuppressLint("SetTextI18n")
class SimonGame(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.SIMON

    private val sequence = mutableListOf<Int>()
    private val pads = mutableListOf<TextView>()
    private var step = 0
    private var playing = false
    private var active = false
    private var tone: ToneGenerator? = null
    private val levelView = Arena.label(ctx, "0", 18f, Arena.AMBER, true)
    private val statusView = Arena.label(ctx, "Tekan Mulai untuk bermain", 14f, Arena.MUTED)

    override fun build(): View = page {
        addView(statRow(statChip("LEVEL", levelView)))
        addView(statusView.apply { setPadding(0, Arena.dp(12), 0, Arena.dp(12)) })
        val grid = GridLayout(ctx).apply {
            columnCount = 2
            rowCount = 2
        }
        PAD_COLORS.forEachIndexed { index, color ->
            val pad = Arena.label(ctx, "", 0f, Arena.TEXT).apply {
                background = Arena.fill(color and 0x33FFFFFF, 20)
                isClickable = true
                setOnClickListener { input(index) }
            }
            grid.addView(
                pad,
                GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                    width = 0
                    height = Arena.dp(104)
                    setMargins(Arena.dp(5), Arena.dp(5), Arena.dp(5), Arena.dp(5))
                },
            )
            pads += pad
        }
        addView(grid)
        addView(
            Arena.button(ctx, "Mulai", Arena.AMBER).apply {
                setOnClickListener { restart() }
                setPadding(0, Arena.dp(14), 0, Arena.dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(18) }
            },
        )
    }

    private fun restart() {
        ui.removeCallbacksAndMessages(null)
        sequence.clear()
        step = 0
        playing = false
        active = true
        levelView.text = "0"
        nextRound()
    }

    private fun nextRound() {
        step = 0
        sequence += Random.nextInt(4)
        levelView.text = sequence.size.toString()
        statusView.text = "Perhatikan lampu..."
        playSequence()
    }

    private fun playSequence() {
        playing = true
        var index = 0
        val runner = object : Runnable {
            override fun run() {
                if (index >= sequence.size) {
                    playing = false
                    statusView.text = "Giliranmu!"
                    return
                }
                flash(sequence[index])
                index++
                ui.postDelayed(this, 650)
            }
        }
        ui.postDelayed(runner, 400)
    }

    private fun flash(index: Int) {
        val pad = pads[index]
        val color = PAD_COLORS[index]
        pad.background = Arena.fill(color, 20)
        beep(index)
        ui.postDelayed({ pad.background = Arena.fill(color and 0x33FFFFFF, 20) }, 320)
    }

    private fun input(index: Int) {
        if (!active || playing) return
        flash(index)
        if (index == sequence[step]) {
            step++
            if (step == sequence.size) {
                record(sequence.size.toFloat())
                statusView.text = "Bagus! Bersiap..."
                ui.postDelayed({ if (active) nextRound() }, 900)
            }
        } else {
            active = false
            val reached = max(0, sequence.size - 1)
            finish(
                "💡",
                "Urutan Salah!",
                "Kamu berhasil mencapai Level $reached. Coba fokus lebih tajam lagi!",
                if (reached >= 2) max(1f, reached * 0.3f) else 0f,
            )
        }
    }

    private fun beep(index: Int) {
        try {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            tone?.startTone(ToneGenerator.TONE_DTMF_1 + index, 300)
        } catch (e: RuntimeException) {
            // A device without a DTMF generator must not break the game.
        }
    }

    override fun stop() {
        super.stop()
        tone?.release()
        tone = null
    }

    private companion object {
        val PAD_COLORS = intArrayOf(Arena.EMERALD, Arena.AMBER, Arena.SKY, Arena.ROSE)
    }
}
