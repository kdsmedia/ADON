package com.altomedia.adon

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Timed and reflex games: each one runs its own clock and stops it through [MiniGame.stop]. */
@SuppressLint("SetTextI18n")
class MathGame(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.MATH

    private var score = 0
    private var timeLeft = 30f
    private var answer = 0
    private val scoreView = Arena.label(ctx, "0", 18f, Arena.SKY, true)
    private val timeView = Arena.label(ctx, "30 dtk", 18f, Arena.TEXT, true)
    private val bar = Arena.bar(ctx, Arena.SKY)
    private val questionView = Arena.label(ctx, "", 34f, Arena.TEXT, true).apply { gravity = Gravity.CENTER }
    private val options = mutableListOf<TextView>()

    override fun build(): View = page {
        addView(statRow(statChip("BENAR", scoreView), statChip("SISA WAKTU", timeView)))
        addView(
            bar.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(14) }
            },
        )
        addView(
            card().apply {
                addView(questionView.apply { setPadding(0, Arena.dp(28), 0, Arena.dp(28)) })
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
            },
        )
        val grid = GridLayout(ctx).apply {
            columnCount = 2
            rowCount = 2
        }
        repeat(4) { index ->
            val button = Arena.label(ctx, "", 24f, Arena.TEXT, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = Arena.fill(0xFF334155.toInt(), 16)
            }
            grid.addView(
                button,
                GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                    width = 0
                    height = Arena.dp(68)
                    setMargins(Arena.dp(5), Arena.dp(5), Arena.dp(5), Arena.dp(5))
                },
            )
            options += button
        }
        addView(grid.apply { setPadding(0, Arena.dp(10), 0, 0) })
        generate()
        startClock()
    }

    private fun startClock() {
        val tick = object : Runnable {
            override fun run() {
                timeLeft = max(0f, timeLeft - 0.1f)
                showTime()
                if (timeLeft <= 0f) {
                    end()
                } else {
                    ui.postDelayed(this, 100)
                }
            }
        }
        ui.post(tick)
    }

    private fun showTime() {
        timeView.text = "${min(30, kotlin.math.ceil(timeLeft).toInt())} dtk"
        bar.progress = ((timeLeft / 30f) * bar.max).toInt()
    }

    private fun generate() {
        val op = when {
            score >= 5 -> OPS.random()
            else -> OPS.take(2).random()
        }
        val a: Int
        val b: Int
        when (op) {
            "+" -> {
                a = Random.nextInt(2, 15 + score * 2)
                b = Random.nextInt(2, 15 + score * 2)
                answer = a + b
            }
            "-" -> {
                b = Random.nextInt(2, 12 + score)
                answer = Random.nextInt(2, 15 + score)
                a = b + answer
            }
            else -> {
                a = Random.nextInt(2, 11)
                b = Random.nextInt(2, 11)
                answer = a * b
            }
        }
        questionView.text = "$a $op $b = ?"

        val choices = mutableSetOf(answer)
        var guard = 0
        while (choices.size < 4 && guard++ < 200) {
            val offset = Random.nextInt(1, 6) * if (Random.nextBoolean()) 1 else -1
            val fake = answer + offset
            if (fake >= 0) choices += fake
        }
        fillChoices(choices)
        choices.shuffled().forEachIndexed { index, value ->
            options[index].text = value.toString()
            options[index].setOnClickListener { check(value) }
        }
    }

    private fun check(value: Int) {
        if (value == answer) {
            score++
            scoreView.text = score.toString()
            timeLeft = min(30f, timeLeft + 1.5f)
        } else {
            timeLeft = max(0f, timeLeft - 2.5f)
        }
        showTime()
        if (timeLeft > 0f) generate()
    }

    private fun end() {
        record(score.toFloat())
        finish(
            "⏱️",
            "Waktu Habis!",
            "Kamu berhasil menjawab $score soal dengan benar!",
            if (score > 0) max(1f, score * 0.15f) else 0f,
        )
    }

    private companion object {
        val OPS = listOf("+", "-", "×")
    }
}

@SuppressLint("SetTextI18n")
class StroopGame(screen: GameScreen) : MiniGame(screen) {

    private class Ink(val name: String, val color: Int)

    override val spec = GameSpecs.STROOP

    private var score = 0
    private var timeLeft = 25
    private var target = ""
    private val scoreView = Arena.label(ctx, "0", 18f, Arena.LIME, true)
    private val timeView = Arena.label(ctx, "25 dtk", 18f, Arena.TEXT, true)
    private val wordView = Arena.label(ctx, "", 40f, Arena.TEXT, true).apply {
        gravity = Gravity.CENTER
        setPadding(0, Arena.dp(30), 0, Arena.dp(30))
    }

    override fun build(): View = page {
        addView(statRow(statChip("SKOR", scoreView), statChip("SISA WAKTU", timeView)))
        addView(
            card().apply {
                addView(wordView)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
            },
        )
        addView(
            Arena.label(ctx, "Pilih warna tintanya, bukan kata yang tertulis.", 12f, Arena.MUTED).apply {
                setPadding(0, Arena.dp(14), 0, Arena.dp(8))
            },
        )
        val grid = GridLayout(ctx).apply {
            columnCount = 2
            rowCount = 2
        }
        INKS.forEachIndexed { index, ink ->
            val button = Arena.button(ctx, ink.name, ink.color, Arena.INK, 15f)
            button.setOnClickListener { answer(ink.name) }
            grid.addView(
                button,
                GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                    width = 0
                    height = Arena.dp(56)
                    setMargins(Arena.dp(5), Arena.dp(5), Arena.dp(5), Arena.dp(5))
                },
            )
        }
        addView(grid)
        next()
        startClock()
    }

    private fun startClock() {
        val tick = object : Runnable {
            override fun run() {
                timeLeft--
                timeView.text = "$timeLeft dtk"
                if (timeLeft <= 0) end() else ui.postDelayed(this, 1000)
            }
        }
        ui.postDelayed(tick, 1000)
    }

    private fun next() {
        val word = INKS.random()
        val ink = INKS.random()
        target = ink.name
        wordView.text = word.name
        wordView.setTextColor(ink.color)
    }

    private fun answer(name: String) {
        if (timeLeft <= 0) return
        score = if (name == target) score + 1 else max(0, score - 1)
        scoreView.text = score.toString()
        next()
    }

    private fun end() {
        record(score.toFloat())
        finish(
            "🎨",
            "Tes Selesai!",
            "Skor fokus warnamu: $score poin!",
            if (score > 0) max(1f, score * 0.12f) else 0f,
        )
    }

    private companion object {
        val INKS = listOf(
            Ink("MERAH", 0xFFF43F5E.toInt()),
            Ink("BIRU", 0xFF38BDF8.toInt()),
            Ink("HIJAU", 0xFF4ADE80.toInt()),
            Ink("KUNING", 0xFFFACC15.toInt()),
        )
    }
}

@SuppressLint("SetTextI18n")
class WhackGame(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.WHACK

    private var score = 0
    private var timeLeft = 25
    private var activeHole = -1
    private var isBomb = false
    private val scoreView = Arena.label(ctx, "0", 18f, Arena.ORANGE, true)
    private val timeView = Arena.label(ctx, "25 dtk", 18f, Arena.TEXT, true)
    private val holes = mutableListOf<TextView>()

    override fun build(): View = page {
        addView(statRow(statChip("SKOR", scoreView), statChip("SISA WAKTU", timeView)))
        val grid = GridLayout(ctx).apply {
            columnCount = 3
            rowCount = 3
        }
        repeat(9) { index ->
            val hole = Arena.label(ctx, HOLE, 30f, Arena.TEXT).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = Arena.fill(Arena.CARD_DEEP, 18, Arena.LINE, 2)
                setOnClickListener { hit(index) }
            }
            grid.addView(
                hole,
                GridLayout.LayoutParams(GridLayout.spec(index / 3), GridLayout.spec(index % 3, 1f)).apply {
                    width = 0
                    height = Arena.dp(88)
                    setMargins(Arena.dp(5), Arena.dp(5), Arena.dp(5), Arena.dp(5))
                },
            )
            holes += hole
        }
        addView(grid.apply { setPadding(0, Arena.dp(14), 0, 0) })
        startClock()
        pop()
    }

    private fun startClock() {
        val tick = object : Runnable {
            override fun run() {
                timeLeft--
                timeView.text = "$timeLeft dtk"
                if (timeLeft <= 0) end() else ui.postDelayed(this, 1000)
            }
        }
        ui.postDelayed(tick, 1000)
    }

    private fun pop() {
        if (activeHole >= 0) holes[activeHole].text = HOLE
        activeHole = Random.nextInt(9)
        isBomb = Random.nextFloat() < 0.25f
        holes[activeHole].text = if (isBomb) "💣" else "🐹"
        ui.postDelayed({ pop() }, 720)
    }

    private fun hit(index: Int) {
        if (index != activeHole || timeLeft <= 0) return
        val hole = holes[index]
        if (isBomb) {
            score = max(0, score - 3)
            hole.text = "💥"
        } else {
            score += 2
            hole.text = "✨"
        }
        scoreView.text = score.toString()
        activeHole = -1
    }

    private fun end() {
        record(score.toFloat())
        finish(
            "🐹",
            "Waktu Habis!",
            "Kamu berhasil menangkap tupai dengan skor $score!",
            if (score > 0) max(1f, score * 0.08f) else 0f,
        )
    }

    private companion object {
        const val HOLE = "🕳️"
    }
}

@SuppressLint("SetTextI18n")
class RpsGame(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.RPS

    private var player = 0
    private var bot = 0
    private var streak = 0
    private val playerView = Arena.label(ctx, "0", 18f, Arena.INDIGO, true)
    private val botView = Arena.label(ctx, "0", 18f, Arena.ROSE, true)
    private val streakView = Arena.label(ctx, "0", 18f, Arena.AMBER, true)
    private val playerHand = Arena.label(ctx, "❔", 44f, Arena.TEXT).apply { gravity = Gravity.CENTER }
    private val botHand = Arena.label(ctx, "❔", 44f, Arena.TEXT).apply { gravity = Gravity.CENTER }
    private val resultView = Arena.label(ctx, "Pilih senjatamu!", 15f, Arena.MUTED, true).apply {
        gravity = Gravity.CENTER
    }

    override fun build(): View = page {
        addView(statRow(statChip("KAMU", playerView), statChip("BOT", botView), statChip("STREAK", streakView)))
        addView(
            card().apply {
                val hands = Arena.row(ctx).apply {
                    addView(playerHand, LinearLayout.LayoutParams(0, Arena.dp(90), 1f))
                    addView(
                        Arena.label(ctx, "vs", 16f, Arena.MUTED, true).apply { gravity = Gravity.CENTER },
                        LinearLayout.LayoutParams(Arena.dp(40), Arena.dp(90)),
                    )
                    addView(botHand, LinearLayout.LayoutParams(0, Arena.dp(90), 1f))
                }
                addView(hands)
                addView(resultView)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
            },
        )
        val actions = Arena.row(ctx).apply {
            CHOICES.forEachIndexed { index, (key, icon) ->
                val button = Arena.button(ctx, "$icon\n$key", Arena.INDIGO, Arena.INK, 16f).apply {
                    setOnClickListener { play(key) }
                }
                addView(
                    button,
                    LinearLayout.LayoutParams(0, Arena.dp(72), 1f).apply {
                        if (index > 0) marginStart = Arena.dp(8)
                        topMargin = Arena.dp(18)
                    },
                )
            }
        }
        addView(actions)
    }

    private fun play(choice: String) {
        val botChoice = CHOICES.random().first
        playerHand.text = ICONS.getValue(choice)
        botHand.text = ICONS.getValue(botChoice)
        when {
            choice == botChoice -> {
                resultView.text = "Seri! Coba lagi."
                resultView.setTextColor(Arena.MUTED)
            }
            beats(choice, botChoice) -> {
                player++
                streak++
                resultView.text = "Kamu Menang! 🎉"
                resultView.setTextColor(Arena.EMERALD)
                record(streak.toFloat())
                if (player % 3 == 0) award(1f)
            }
            else -> {
                bot++
                streak = 0
                resultView.text = "Komputer Menang! 🤖"
                resultView.setTextColor(Arena.ROSE)
            }
        }
        playerView.text = player.toString()
        botView.text = bot.toString()
        streakView.text = streak.toString()
    }

    private fun beats(mine: String, theirs: String): Boolean =
        (mine == "batu" && theirs == "gunting") ||
            (mine == "gunting" && theirs == "kertas") ||
            (mine == "kertas" && theirs == "batu")

    private companion object {
        val ICONS = mapOf("batu" to "✊", "gunting" to "✌️", "kertas" to "🖐️")
        val CHOICES = listOf("batu" to "✊", "gunting" to "✌️", "kertas" to "🖐️")
    }
}

@SuppressLint("SetTextI18n")
class SeqGame(screen: GameScreen) : MiniGame(screen) {

    override val spec = GameSpecs.SEQ

    private var score = 0
    private var lives = 3
    private var answer = 0
    private val scoreView = Arena.label(ctx, "0", 18f, Arena.TEAL, true)
    private val livesView = Arena.label(ctx, "❤️❤️❤️", 16f, Arena.ROSE, true)
    private val seqRow = Arena.row(ctx).apply {
        gravity = Gravity.CENTER
        setPadding(0, Arena.dp(26), 0, Arena.dp(26))
    }
    private val options = mutableListOf<TextView>()

    override fun build(): View = page {
        addView(statRow(statChip("BENAR", scoreView), statChip("NYAWA", livesView)))
        addView(
            card().apply {
                addView(seqRow)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
            },
        )
        addView(
            Arena.label(ctx, "Tebak angka berikutnya.", 12f, Arena.MUTED).apply {
                setPadding(0, Arena.dp(14), 0, Arena.dp(8))
            },
        )
        val grid = GridLayout(ctx).apply {
            columnCount = 2
            rowCount = 2
        }
        repeat(4) { index ->
            val button = Arena.label(ctx, "", 24f, Arena.TEXT, true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                background = Arena.fill(0xFF334155.toInt(), 16)
            }
            grid.addView(
                button,
                GridLayout.LayoutParams(GridLayout.spec(index / 2), GridLayout.spec(index % 2, 1f)).apply {
                    width = 0
                    height = Arena.dp(66)
                    setMargins(Arena.dp(5), Arena.dp(5), Arena.dp(5), Arena.dp(5))
                },
            )
            options += button
        }
        addView(grid)
        next()
    }

    private fun next() {
        val start = Random.nextInt(1, 11)
        val step = Random.nextInt(2, 8)
        val values = mutableListOf<Int>()
        if (score >= 4 && Random.nextFloat() < 0.4f) {
            val factor = if (Random.nextBoolean()) 2 else 3
            var current = Random.nextInt(1, 4)
            repeat(4) {
                values += current
                current *= factor
            }
            answer = current
        } else {
            repeat(4) { values += start + step * it }
            answer = start + step * 4
        }

        seqRow.removeAllViews()
        values.forEach { value ->
            seqRow.addView(
                Arena.label(ctx, value.toString(), 20f, Arena.TEXT, true).apply {
                    setPadding(Arena.dp(4), 0, Arena.dp(4), 0)
                },
            )
            seqRow.addView(Arena.label(ctx, "•", 14f, Arena.MUTED))
        }
        seqRow.addView(Arena.pill(ctx, "?", Arena.TEAL))

        val choices = mutableSetOf(answer)
        var guard = 0
        while (choices.size < 4 && guard++ < 200) {
            val fake = answer + Random.nextInt(1, 8) * if (Random.nextBoolean()) 1 else -1
            if (fake > 0) choices += fake
        }
        fillChoices(choices)
        choices.shuffled().forEachIndexed { index, value ->
            options[index].text = value.toString()
            options[index].setOnClickListener { check(value) }
        }
    }

    private fun check(value: Int) {
        if (value == answer) {
            score++
            scoreView.text = score.toString()
            record(score.toFloat())
            next()
        } else {
            lives--
            livesView.text = if (lives > 0) "❤️".repeat(lives) else "💔"
            if (lives <= 0) {
                finish(
                    "🔢",
                    "Nyawa Habis!",
                    "Kamu berhasil memecahkan $score pola deret logika!",
                    if (score > 0) max(1f, score * 0.2f) else 0f,
                )
            }
        }
    }
}
