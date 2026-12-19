package com.altomedia.adon

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/** What the arena needs from its host screen; keeps the game code free of activity plumbing. */
interface ArenaHost {
    val arenaContext: Context
    val isAdmin: Boolean
    val accountEmail: String?
    fun signOut()
    fun showSettings()
    fun showAppInfo()
    fun arenaString(res: Int): String
    fun openInbox()
    fun inboxUnread(): Int
}

/**
 * The whole player experience: game grid, progress tabs and the ten games themselves.
 * It lives inside [MainActivity] so the login, permission and sync logic stays in one place.
 */
@SuppressLint("SetTextI18n")
class GameScreen(private val host: ArenaHost) {

    val context: Context get() = host.arenaContext
    val store = GameStore(context)

    /** Transparent on purpose: MainActivity paints the gradient behind the system bars. */
    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val titleView = Arena.label(context, "", 19f, Arena.TEXT, true).apply {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val subtitleView = Arena.label(context, "", 12f, Arena.MUTED).apply {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val coinsView = Arena.label(context, "", 13f, Arena.AMBER, true).apply {
        background = Arena.fill(0x33FBBF24, 20)
        setPadding(Arena.dp(10), Arena.dp(5), Arena.dp(10), Arena.dp(5))
    }
    private val backView = Arena.label(context, "‹", 30f, Arena.TEXT, true).apply {
        gravity = Gravity.CENTER
        setPadding(Arena.dp(12), 0, Arena.dp(10), 0)
        isClickable = true
        isVisible = false
        setOnClickListener { showHome() }
    }
    private val inboxView = Arena.label(context, "🔔", 16f, Arena.TEXT, true).apply {
        gravity = Gravity.CENTER
        setPadding(Arena.dp(10), Arena.dp(6), Arena.dp(10), Arena.dp(6))
        background = Arena.fill(0x22FFFFFF, 20)
        isClickable = true
        setOnClickListener { host.openInbox() }
    }
    private val header = Arena.row(context)
    private val content = FrameLayout(context)
    private val navBar = Arena.row(context).apply { gravity = Gravity.CENTER }
    private val navItems = LinkedHashMap<String, LinearLayout>()
    private var game: MiniGame? = null
    private var tab = TAB_HOME

    init {
        header.setPadding(Arena.dp(12), Arena.dp(10), Arena.dp(12), Arena.dp(10))
        header.addView(backView)
        header.addView(
            Arena.column(context).apply {
                addView(titleView)
                addView(subtitleView)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        header.addView(coinsView)
        header.addView(
            inboxView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = Arena.dp(8) },
        )
        header.setOnLongClickListener {
            hiddenMenu()
            true
        }
        root.addView(
            header,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(
            navBar,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        buildNav()
        navBar.setPadding(Arena.dp(12), Arena.dp(6), Arena.dp(12), Arena.dp(6))
        showHome()
    }

    fun view(): View = root

    fun refresh() {
        coinsView.text = "🪙 ${store.coins}"
        val unread = host.inboxUnread()
        inboxView.text = if (unread > 0) "🔔 $unread" else "🔔"
    }

    /** Stops any running clock before the host activity goes away. */
    fun release() {
        game?.stop()
        game = null
    }

    /** True when the back press was consumed by the arena instead of closing the app. */
    fun handleBack(): Boolean {
        if (game == null && tab == TAB_HOME) return false
        showHome()
        return true
    }

    fun openGame(id: String) {
        val spec = GameSpecs.byId(id)
        game?.stop()
        val next = when (id) {
            "memory" -> MemoryGame(this)
            "simon" -> SimonGame(this)
            "math" -> MathGame(this)
            "puzzle15" -> Puzzle15Game(this)
            "word" -> WordGame(this)
            "speed16" -> Speed16Game(this)
            "stroop" -> StroopGame(this)
            "whack" -> WhackGame(this)
            "rps" -> RpsGame(this)
            else -> SeqGame(this)
        }
        game = next
        tab = TAB_HOME
        titleView.text = spec.title.uppercase(Locale.getDefault())
        subtitleView.text = spec.subtitle
        backView.isVisible = true
        highlightNav(null)
        content.removeAllViews()
        content.addView(
            next.build(),
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
    }

    fun showHome() {
        game?.stop()
        game = null
        tab = TAB_HOME
        titleView.text = "ARENA ADON"
        subtitleView.text = "Level ${store.level} · ${store.rank.icon} ${store.rank.name}"
        backView.isVisible = false
        highlightNav(TAB_HOME)
        swap(hub())
        refresh()
    }

    fun reward(spec: GameSpec, multiplier: Float) {
        val reward = store.recordGame(spec.id, multiplier)
        refresh()
        if (reward.levelUp) {
            toast("🎉 Naik ke Level ${reward.level}! ${reward.rank.icon} ${reward.rank.name}")
        } else {
            toast("✨ +${reward.xp} XP & +${reward.coins} 🪙 Koin")
        }
    }

    fun showResult(emoji: String, title: String, desc: String, retry: () -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle("$emoji $title")
            .setMessage(desc)
            .setPositiveButton("Main Lagi") { _, _ -> retry() }
            .setNegativeButton("Menu") { _, _ -> showHome() }
            .setCancelable(false)
            .show()
    }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun swap(view: View) {
        content.removeAllViews()
        content.addView(
            view,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
    }

    // ---------------------------------------------------------------- navigation

    private fun buildNav() {
        listOf(
            TAB_HOME to ("🏠" to "Beranda"),
            TAB_POINTS to ("⭐" to "Poin"),
            TAB_BONUS to ("🎁" to "Bonus"),
            TAB_RANK to ("🏆" to "Peringkat"),
            TAB_PROFILE to ("👤" to "Profil"),
        ).forEach { (key, labels) ->
            val item = Arena.column(context).apply {
                gravity = Gravity.CENTER
                setPadding(0, Arena.dp(6), 0, Arena.dp(6))
                isClickable = true
                setOnClickListener { selectTab(key) }
                addView(Arena.label(context, labels.first, 17f).apply { gravity = Gravity.CENTER })
                addView(Arena.label(context, labels.second, 10f, Arena.MUTED, true).apply { gravity = Gravity.CENTER })
            }
            navBar.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            navItems[key] = item
        }
    }

    private fun highlightNav(key: String?) {
        navItems.forEach { (id, item) ->
            val on = id == key
            item.alpha = if (on) 1f else 0.55f
            item.background = if (on) Arena.fill(0x22FFFFFF, 14) else null
        }
    }

    private fun selectTab(key: String) {
        game?.stop()
        game = null
        backView.isVisible = false
        tab = key
        highlightNav(key)
        titleView.text = when (key) {
            TAB_POINTS -> "POIN & LEVEL"
            TAB_BONUS -> "BONUS HARIAN"
            TAB_RANK -> "PERINGKAT"
            TAB_PROFILE -> "PROFIL"
            else -> "ARENA ADON"
        }
        subtitleView.text = when (key) {
            TAB_POINTS -> "Kumpulkan XP untuk naik peringkat"
            TAB_BONUS -> "Hadiah harian dan misi"
            TAB_RANK -> "Rekor pribadi di setiap game"
            TAB_PROFILE -> "Akun yang sedang masuk"
            else -> "Level ${store.level} · ${store.rank.icon} ${store.rank.name}"
        }
        swap(
            when (key) {
                TAB_POINTS -> pointsTab()
                TAB_BONUS -> bonusTab()
                TAB_RANK -> rankTab()
                TAB_PROFILE -> profileTab()
                else -> hub()
            },
        )
        refresh()
    }

    private fun hiddenMenu() {
        val items = mutableListOf(host.arenaString(R.string.sign_out))
        if (host.isAdmin) items.add(host.arenaString(R.string.open_settings))
        items.add(host.arenaString(R.string.menu_app_info))
        MaterialAlertDialogBuilder(context)
            .setTitle("ADON")
            .setItems(items.toTypedArray()) { _, which ->
                when {
                    which == 0 -> host.signOut()
                    host.isAdmin && which == 1 -> host.showSettings()
                    else -> host.showAppInfo()
                }
            }
            .show()
    }

    // ---------------------------------------------------------------- hub

    private fun hub(): View {
        val width = context.resources.configuration.screenWidthDp
        val side = Arena.dp(ScreenFit.sidePadding(width))
        val col = Arena.column(context).apply {
            setPadding(side, Arena.dp(8), side, Arena.dp(28))
        }
        col.addView(playerCard())
        col.addView(
            Arena.label(context, "PILIH PERMAINAN", 12f, Arena.MUTED, true).apply {
                setPadding(0, Arena.dp(20), 0, Arena.dp(10))
            },
        )
        GameSpecs.ALL.chunked(ScreenFit.columns(width)).forEach { pair ->
            val row = Arena.row(context).apply { gravity = Gravity.TOP }
            pair.forEach { spec ->
                row.addView(
                    gameCard(spec),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (row.isNotEmpty()) marginStart = Arena.dp(10)
                    },
                )
            }
            if (pair.size == 1) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = Arena.dp(10) })
            }
            col.addView(row)
        }
        return ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(col)
        }
    }

    private fun playerCard(): View = Arena.column(context).apply {
        background = Arena.gradient(0xFF312E81.toInt(), 0xFF1E1B4B.toInt(), 24)
        setPadding(Arena.dp(16), Arena.dp(16), Arena.dp(16), Arena.dp(14))
        val top = Arena.row(context).apply {
            addView(
                Arena.label(context, store.rank.icon, 24f).apply {
                    gravity = Gravity.CENTER
                    background = Arena.fill(0x33FFFFFF, 22)
                    layoutParams = LinearLayout.LayoutParams(Arena.dp(50), Arena.dp(50))
                },
            )
            addView(
                Arena.column(context).apply {
                    addView(Arena.label(context, "Pemain Cerdas", 17f, Arena.TEXT, true))
                    addView(
                        Arena.label(
                            context,
                            "Level ${store.level} · ${store.rank.name}",
                            12f,
                            Arena.MUTED,
                        ),
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = Arena.dp(12) }
                },
            )
            addView(
                Arena.label(context, "🪙 ${store.coins}", 14f, Arena.AMBER, true).apply {
                    background = Arena.fill(0x33FBBF24, 18)
                    setPadding(Arena.dp(10), Arena.dp(6), Arena.dp(10), Arena.dp(6))
                },
            )
        }
        addView(top)
        addView(
            Arena.bar(context, Arena.EMERALD).apply {
                progress = (store.levelXp * max / GameStore.XP_PER_LEVEL)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(14) }
            },
        )
        addView(
            Arena.label(context, "${store.levelXp} / ${GameStore.XP_PER_LEVEL} XP", 11f, Arena.MUTED).apply {
                setPadding(0, Arena.dp(6), 0, 0)
            },
        )
    }

    private fun gameCard(spec: GameSpec): View = Arena.column(context).apply {
        background = Arena.fill(Arena.CARD, 20, Arena.LINE, 1)
        setPadding(Arena.dp(12), Arena.dp(12), Arena.dp(12), Arena.dp(12))
        minimumHeight = Arena.dp(168)
        isClickable = true
        setOnClickListener { openGame(spec.id) }
        addView(
            Arena.row(context).apply {
                addView(
                    Arena.label(context, spec.emoji, 20f).apply {
                        gravity = Gravity.CENTER
                        background = Arena.fill(spec.accent and 0x33FFFFFF, 14)
                        layoutParams = LinearLayout.LayoutParams(Arena.dp(40), Arena.dp(40))
                    },
                )
                addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                addView(Arena.pill(context, spec.tag, spec.accent))
            },
        )
        addView(
            Arena.label(context, spec.title, 15f, Arena.TEXT, true).apply {
                setPadding(0, Arena.dp(12), 0, 0)
                maxLines = 2
            },
        )
        addView(
            Arena.label(context, "Rekor: ${spec.format(store.record(spec.recordKey))}", 11f, Arena.MUTED).apply {
                setPadding(0, Arena.dp(4), 0, 0)
            },
        )
        addView(
            Arena.button(context, "Mainkan", spec.accent, Arena.INK, 14f).apply {
                setOnClickListener { openGame(spec.id) }
                setPadding(0, Arena.dp(10), 0, Arena.dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(12) }
            },
        )
    }

    // ---------------------------------------------------------------- tabs

    private fun tabPage(block: LinearLayout.() -> Unit): View =
        ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            addView(
                Arena.column(context).apply {
                    setPadding(Arena.dp(16), Arena.dp(12), Arena.dp(16), Arena.dp(28))
                    block()
                },
            )
        }

    private fun pointsTab(): View = tabPage {
        val row = Arena.row(context)
        row.addView(bigStat("🪙", "Koin", "${store.coins}", Arena.AMBER), weight(0))
        row.addView(bigStat("⚡", "XP", "${store.xp}", Arena.SKY), weight(1))
        addView(row)
        val second = Arena.row(context).apply { setPadding(0, Arena.dp(10), 0, 0) }
        second.addView(bigStat("🏅", "Level", "${store.level}", Arena.EMERALD), weight(0))
        second.addView(bigStat("🔥", "Streak", "${store.dailyStreak} hari", Arena.ORANGE), weight(1))
        addView(second)
        addView(
            card().apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
                addView(Arena.label(context, "Menuju Level ${store.level + 1}", 14f, Arena.TEXT, true))
                addView(
                    Arena.bar(context, Arena.EMERALD).apply {
                        progress = (store.levelXp * max / GameStore.XP_PER_LEVEL)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = Arena.dp(12) }
                    },
                )
                addView(
                    Arena.label(context, "${store.levelXp} / ${GameStore.XP_PER_LEVEL} XP", 12f, Arena.MUTED).apply {
                        setPadding(0, Arena.dp(8), 0, 0)
                    },
                )
            },
        )
        addView(
            Arena.label(
                context,
                "Setiap game yang selesai memberi ${GameStore.GAME_XP} XP dan ${GameStore.GAME_COINS} koin. " +
                    "Bonus lebih besar kalau kamu bermain bagus.",
                12f,
                Arena.MUTED,
            ).apply { setPadding(0, Arena.dp(16), 0, 0) },
        )
    }

    private fun bonusTab(): View = tabPage {
        addView(
            card().apply {
                addView(Arena.label(context, "Bonus Harian", 16f, Arena.TEXT, true))
                addView(
                    Arena.label(
                        context,
                        "Streak ${store.dailyStreak} hari. Semakin rajin, bonusnya semakin besar.",
                        12f,
                        Arena.MUTED,
                    ).apply { setPadding(0, Arena.dp(6), 0, 0) },
                )
                val available = store.dailyAvailable()
                addView(
                    Arena.button(
                        context,
                        if (available) "Ambil Bonus" else "Sudah diambil hari ini",
                        if (available) Arena.AMBER else Arena.CARD_DEEP,
                        if (available) Arena.INK else Arena.MUTED,
                    ).apply {
                        isEnabled = available
                        setOnClickListener {
                            val reward = store.claimDaily()
                            if (reward == null) {
                                toast("Bonus hari ini sudah diambil")
                            } else {
                                toast("🎁 +${reward.xp} XP & +${reward.coins} 🪙")
                            }
                            selectTab(TAB_BONUS)
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { topMargin = Arena.dp(12) }
                    },
                )
            },
        )
        addView(
            Arena.label(context, "MISI", 12f, Arena.MUTED, true).apply {
                setPadding(0, Arena.dp(20), 0, Arena.dp(10))
            },
        )
        store.quests().forEach { state -> addView(questCard(state)) }
    }

    private fun questCard(state: GameStore.QuestState): View = card().apply {
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = Arena.dp(10) }
        addView(
            Arena.row(context).apply {
                addView(
                    Arena.column(context).apply {
                        addView(Arena.label(context, state.quest.title, 14f, Arena.TEXT, true))
                        addView(Arena.label(context, state.quest.desc, 11f, Arena.MUTED))
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
                addView(
                    Arena.label(
                        context,
                        "${minOf(state.progress, state.quest.target)}/${state.quest.target}",
                        13f,
                        if (state.done) Arena.EMERALD else Arena.MUTED,
                        true,
                    ),
                )
            },
        )
        val claimed = state.claimed
        addView(
            Arena.button(
                context,
                when {
                    claimed -> "Sudah diklaim"
                    state.done -> "Klaim +${state.quest.xp} XP"
                    else -> "Belum selesai"
                },
                when {
                    claimed -> Arena.CARD_DEEP
                    state.done -> Arena.EMERALD
                    else -> Arena.CARD_DEEP
                },
                when {
                    claimed -> Arena.MUTED
                    state.done -> Arena.INK
                    else -> Arena.MUTED
                },
                13f,
            ).apply {
                isEnabled = state.done && !claimed
                setOnClickListener {
                    val reward = store.claimQuest(state.quest.id)
                    if (reward != null) toast("🎯 +${reward.xp} XP & +${reward.coins} 🪙")
                    selectTab(TAB_BONUS)
                }
                setPadding(0, Arena.dp(10), 0, Arena.dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(10) }
            },
        )
    }

    private fun rankTab(): View = tabPage {
        addView(
            card().apply {
                addView(Arena.label(context, "Peringkat Kamu", 12f, Arena.MUTED))
                addView(
                    Arena.label(context, "${store.rank.icon} ${store.rank.name}", 20f, Arena.TEXT, true).apply {
                        setPadding(0, Arena.dp(4), 0, 0)
                    },
                )
                addView(Arena.label(context, "Level ${store.level}", 12f, Arena.EMERALD, true))
            },
        )
        addView(
            Arena.label(context, "TANGGA PERINGKAT", 12f, Arena.MUTED, true).apply {
                setPadding(0, Arena.dp(20), 0, Arena.dp(10))
            },
        )
        GameStore.RANKS.forEach { rank ->
            val current = rank == store.rank
            addView(
                Arena.row(context).apply {
                    background = Arena.fill(if (current) 0x2234D399 else Arena.CARD, 16, if (current) Arena.EMERALD else Arena.LINE, 1)
                    setPadding(Arena.dp(12), Arena.dp(10), Arena.dp(12), Arena.dp(10))
                    addView(Arena.label(context, rank.icon, 18f))
                    addView(
                        Arena.label(context, rank.name, 14f, if (current) Arena.EMERALD else Arena.TEXT, current).apply {
                            setPadding(Arena.dp(10), 0, 0, 0)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        },
                    )
                    addView(Arena.label(context, "Lv ${rank.minLevel}+", 11f, Arena.MUTED))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = Arena.dp(8) }
                },
            )
        }
        addView(
            Arena.label(context, "REKOR PRIBADI", 12f, Arena.MUTED, true).apply {
                setPadding(0, Arena.dp(20), 0, Arena.dp(10))
            },
        )
        GameSpecs.ALL.forEach { spec ->
            addView(
                Arena.row(context).apply {
                    setPadding(0, Arena.dp(6), 0, Arena.dp(6))
                    addView(Arena.label(context, spec.emoji, 16f))
                    addView(
                        Arena.label(context, spec.title, 13f, Arena.TEXT).apply {
                            setPadding(Arena.dp(10), 0, 0, 0)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        },
                    )
                    addView(Arena.label(context, spec.format(store.record(spec.recordKey)), 13f, spec.accent, true))
                },
            )
        }
    }

    private fun profileTab(): View = tabPage {
        val email = host.accountEmail
        addView(
            card().apply {
                addView(
                    Arena.row(context).apply {
                        addView(
                            Arena.label(context, store.rank.icon, 26f).apply {
                                gravity = Gravity.CENTER
                                background = Arena.fill(0x33FFFFFF, 24)
                                layoutParams = LinearLayout.LayoutParams(Arena.dp(56), Arena.dp(56))
                            },
                        )
                        addView(
                            Arena.column(context).apply {
                                addView(Arena.label(context, "Pemain Cerdas", 17f, Arena.TEXT, true))
                                addView(Arena.label(context, email ?: "Belum masuk", 12f, Arena.MUTED))
                                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                                    .apply { marginStart = Arena.dp(12) }
                            },
                        )
                    },
                )
            },
        )
        addView(
            card().apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(12) }
                addView(infoRow("Level", "${store.level} (${store.rank.name})"))
                addView(infoRow("Total XP", "${store.xp}"))
                addView(infoRow("Koin", "${store.coins}"))
                addView(infoRow("Game dimainkan", "${store.totalPlayed}"))
                addView(infoRow("Jenis game dicoba", "${store.gamesTried.size} dari ${GameSpecs.ALL.size}"))
            },
        )
        addView(
            Arena.button(context, "Keluar akun", 0xFF7F1D1D.toInt(), Arena.TEXT).apply {
                setOnClickListener { host.signOut() }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = Arena.dp(16) }
            },
        )
        if (host.isAdmin) {
            addView(
                Arena.button(context, "Buka pengaturan panel", Arena.CARD_DEEP, Arena.TEXT).apply {
                    setOnClickListener { host.showSettings() }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = Arena.dp(10) }
                },
            )
        }
    }

    private fun infoRow(label: String, value: String): View = Arena.row(context).apply {
        setPadding(0, Arena.dp(6), 0, Arena.dp(6))
        addView(Arena.label(context, label, 13f, Arena.MUTED).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(Arena.label(context, value, 13f, Arena.TEXT, true))
    }

    private fun bigStat(emoji: String, label: String, value: String, accent: Int): View =
        Arena.column(context).apply {
            background = Arena.fill(Arena.CARD, 20, Arena.LINE, 1)
            setPadding(Arena.dp(14), Arena.dp(14), Arena.dp(14), Arena.dp(14))
            addView(Arena.label(context, emoji, 18f))
            addView(
                Arena.label(context, value, 22f, accent, true).apply { setPadding(0, Arena.dp(6), 0, 0) },
            )
            addView(Arena.label(context, label, 11f, Arena.MUTED))
        }

    private fun weight(index: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (index > 0) marginStart = Arena.dp(10)
        }

    private fun card(): LinearLayout = Arena.column(context).apply {
        background = Arena.fill(Arena.CARD, 20, Arena.LINE, 1)
        setPadding(Arena.dp(14), Arena.dp(14), Arena.dp(14), Arena.dp(14))
    }

    private companion object {
        const val TAB_HOME = "home"
        const val TAB_POINTS = "points"
        const val TAB_BONUS = "bonus"
        const val TAB_RANK = "rank"
        const val TAB_PROFILE = "profile"
    }
}
