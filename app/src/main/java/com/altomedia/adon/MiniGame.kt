package com.altomedia.adon

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One arena game. The screen builds it once, keeps it while it is open and calls [stop] when the
 * player leaves, so no timer keeps running in the background.
 */
abstract class MiniGame(protected val screen: GameScreen) {

    protected val ctx = screen.context
    protected val store get() = screen.store
    protected val ui = Handler(Looper.getMainLooper())

    abstract val spec: GameSpec
    abstract fun build(): View

    open fun stop() {
        ui.removeCallbacksAndMessages(null)
    }

    protected fun page(block: LinearLayout.() -> Unit): View {
        val col = Arena.column(ctx).apply {
            setPadding(Arena.dp(16), Arena.dp(12), Arena.dp(16), Arena.dp(28))
            block()
        }
        return ScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            addView(col)
        }
    }

    protected fun statChip(title: String, value: TextView): LinearLayout = Arena.column(ctx).apply {
        background = Arena.fill(Arena.CARD_DEEP, 16, Arena.LINE, 1)
        setPadding(Arena.dp(12), Arena.dp(8), Arena.dp(12), Arena.dp(8))
        addView(Arena.label(ctx, title, 10f, Arena.MUTED))
        addView(value)
    }

    protected fun statRow(vararg chips: LinearLayout): LinearLayout = Arena.row(ctx).apply {
        chips.forEachIndexed { index, chip ->
            val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (index > 0) params.marginStart = Arena.dp(8)
            chip.layoutParams = params
            addView(chip)
        }
    }

    /** Guarantees four distinct answers even if the random decoys kept colliding. */
    protected fun fillChoices(choices: MutableSet<Int>) {
        var extra = (choices.maxOrNull() ?: 0) + 1
        while (choices.size < 4) choices += extra++
    }

    protected fun heading(text: String): TextView = Arena.label(ctx, text, 13f, Arena.MUTED, true).apply {
        setPadding(0, Arena.dp(16), 0, Arena.dp(8))
    }

    protected fun card(radius: Int = 20): LinearLayout = Arena.column(ctx).apply {
        background = Arena.fill(Arena.CARD, radius, Arena.LINE, 1)
        setPadding(Arena.dp(14), Arena.dp(14), Arena.dp(14), Arena.dp(14))
    }

    /** Saves the personal record and celebrates it, so every game reports the same way. */
    protected fun record(value: Float) {
        if (store.submitRecord(spec.recordKey, value, spec.lowerIsBetter)) {
            screen.toast("🏅 Rekor baru: ${spec.format(value)}")
        }
    }

    protected fun award(multiplier: Float) {
        screen.reward(spec, multiplier)
    }

    /** Ends the round: stops the clock, pays the reward and offers a retry. */
    protected fun finish(emoji: String, title: String, desc: String, multiplier: Float) {
        stop()
        if (multiplier > 0f) award(multiplier)
        screen.showResult(emoji, title, desc) { screen.openGame(spec.id) }
    }
}
