package com.altomedia.adon

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** One entry of the arena menu, plus how its record is stored and shown. */
data class GameSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val emoji: String,
    val tag: String,
    val accent: Int,
    val recordKey: String,
    val lowerIsBetter: Boolean,
    val format: (Float?) -> String,
)

object GameSpecs {
    private fun steps(value: Float?) = value?.let { "${it.roundToInt()} langkah" } ?: "-"
    private fun count(value: Float?) = value?.let { "${it.roundToInt()}" } ?: "-"
    private fun seconds(value: Float?) = value?.let { String.format(Locale.US, "%.1f dtk", it) } ?: "-"

    val MEMORY = GameSpec("memory", "Cari Pasangan", "Temukan semua 8 pasangan emoji", "🃏", "Ingatan", Arena.EMERALD, "best_memory", true, ::steps)
    val SIMON = GameSpec("simon", "Urutan Lampu", "Ingat dan ikuti pola warnanya", "🚦", "Fokus", Arena.AMBER, "best_simon", false, ::count)
    val MATH = GameSpec("math", "Hitung Cepat", "Jawab soal hitungan sebelum waktu habis", "➗", "Berhitung", Arena.SKY, "best_math", false, ::count)
    val PUZZLE15 = GameSpec("puzzle15", "Geser Angka", "Urutkan kotak angka 1 sampai 15", "🧩", "Strategi", Arena.PURPLE, "best_puzzle15", true, ::steps)
    val WORD = GameSpec("word", "Susun Kata", "Rangkai huruf acak sesuai petunjuk", "🔤", "Kata", Arena.ROSE, "best_word", false, ::count)
    val SPEED16 = GameSpec("speed16", "Ketuk 1 - 16", "Ketuk angka 1 sampai 16 secepat kilat", "⚡", "Cekatan", Arena.CYAN, "best_speed16", true, ::seconds)
    val STROOP = GameSpec("stroop", "Tebak Warna", "Pilih warna tintanya, bukan tulisannya", "🎨", "Warna", Arena.LIME, "best_stroop", false, ::count)
    val WHACK = GameSpec("whack", "Tangkap Tupai", "Ketuk tupai yang muncul, hindari bom", "🐹", "Refleks", Arena.ORANGE, "best_whack", false, ::count)
    val RPS = GameSpec("rps", "Suit Jepang", "Batu, gunting, kertas melawan bot", "✊", "Keberuntungan", Arena.INDIGO, "best_rps", false, ::count)
    val SEQ = GameSpec("seq", "Deret Logika", "Tebak angka berikutnya pada pola", "🔢", "Logika", Arena.TEAL, "best_seq", false, ::count)

    val ALL = listOf(MEMORY, SIMON, MATH, PUZZLE15, WORD, SPEED16, STROOP, WHACK, RPS, SEQ)

    fun byId(id: String): GameSpec = ALL.first { it.id == id }
}

/** Shared look for the arena: dark cards, rounded buttons and one type scale. */
object Arena {
    val BG_TOP = 0xFF1E293B.toInt()
    val BG_BOTTOM = 0xFF0F172A.toInt()
    val CARD = 0xFF1E293B.toInt()
    val CARD_DEEP = 0xFF0F172A.toInt()
    val LINE = 0xFF334155.toInt()
    val TEXT = 0xFFF1F5F9.toInt()
    val MUTED = 0xFF94A3B8.toInt()
    val INK = 0xFF0F172A.toInt()

    val EMERALD = 0xFF34D399.toInt()
    val AMBER = 0xFFFBBF24.toInt()
    val SKY = 0xFF38BDF8.toInt()
    val PURPLE = 0xFFA78BFA.toInt()
    val ROSE = 0xFFFB7185.toInt()
    val CYAN = 0xFF22D3EE.toInt()
    val LIME = 0xFFA3E635.toInt()
    val ORANGE = 0xFFFB923C.toInt()
    val INDIGO = 0xFF818CF8.toInt()
    val TEAL = 0xFF2DD4BF.toInt()

    private val rounded = Typeface.create("sans-serif-rounded", Typeface.NORMAL)
    private val roundedBold = Typeface.create("sans-serif-rounded", Typeface.BOLD)

    fun dp(value: Int): Int =
        (value * android.content.res.Resources.getSystem().displayMetrics.density).roundToInt()

    fun fill(color: Int, radius: Int = 20, stroke: Int? = null, strokeWidth: Int = 2): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
            setColor(color)
            if (stroke != null) setStroke(dp(strokeWidth), stroke)
        }

    fun gradient(from: Int, to: Int, radius: Int = 20): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(from, to)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radius).toFloat()
        }

    fun label(
        ctx: Context,
        text: CharSequence,
        size: Float = 14f,
        color: Int = TEXT,
        bold: Boolean = false,
    ): TextView = TextView(ctx).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = if (bold) roundedBold else rounded
        includeFontPadding = false
    }

    fun pill(ctx: Context, text: CharSequence, accent: Int): TextView =
        label(ctx, text, 10f, accent, true).apply {
            background = fill((accent and 0x00FFFFFF) or 0x22000000, 20, (accent and 0x00FFFFFF) or 0x55000000, 1)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        }

    fun button(
        ctx: Context,
        text: CharSequence,
        bg: Int,
        fg: Int = INK,
        size: Float = 16f,
    ): TextView = label(ctx, text, size, fg, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), fill(bg, 16), null)
        isClickable = true
        isFocusable = true
    }

    /** Horizontal progress bar with the arena colours, used for XP and countdowns. */
    fun bar(ctx: Context, color: Int): ProgressBar =
        ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            minimumHeight = dp(10)
            progressDrawable = LayerDrawable(
                arrayOf(
                    fill(CARD_DEEP, 8),
                    ClipDrawable(fill(color, 8), Gravity.START, ClipDrawable.HORIZONTAL),
                ),
            ).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
        }

    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
}
