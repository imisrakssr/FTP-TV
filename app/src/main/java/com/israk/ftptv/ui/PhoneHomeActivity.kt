package com.israk.ftptv.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.israk.ftptv.FtpTvApp
import com.israk.ftptv.data.Channel
import com.israk.ftptv.data.Lists
import com.israk.ftptv.data.Updater
import kotlinx.coroutines.launch

/** Phone home: ☰ categories drawer + channel grid, floating pill tab bar, transparent status bar. */
class PhoneHomeActivity : ComponentActivity() {

    private val app = FtpTvApp.instance
    private val prefs get() = app.prefs
    private var tab = 0 // 0 live, 1 favorites
    private var key = "all"

    private lateinit var chips: RecyclerView
    private lateinit var title: TextView
    private lateinit var drawer: FrameLayout
    private lateinit var drawerPanel: LinearLayout
    private val drawerBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeDrawer()
    }
    private lateinit var grid: RecyclerView
    private lateinit var empty: TextView
    private lateinit var manage: TextView
    private lateinit var chipAdapter: ListAdapter<Lists.Entry>
    private lateinit var gridAdapter: ListAdapter<Channel>
    private val tabViews = ArrayList<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            build()
        } catch (e: Throwable) {
            // never leave a phone user at a dead app: save the report and fall back to the player screen
            runCatching {
                val sw = java.io.StringWriter(); e.printStackTrace(java.io.PrintWriter(sw))
                FtpTvApp.crashFile(this).writeText("PhoneHomeActivity failed to open\n\n$sw")
            }
            startActivity(Intent(this, PlayerActivity::class.java))
            finish()
        }
    }

    private fun build() {
        val root = FrameLayout(this).apply { setBackgroundColor(C.BG) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(20), dp(14), 0) }
        root.addView(col, flp(MATCH, MATCH))

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // ☰ opens the categories drawer; the title shows which category the grid is showing
        top.addView(label("☰", 24f, bold = true).apply {
            gravity = Gravity.CENTER; isClickable = true
            background = rounded(0x1FFFFFFF, dpf(22f))
            contentDescription = "Categories"
            setOnClickListener { openDrawer() }
        }, lp(dp(44), dp(44)).apply { rightMargin = dp(12) })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("FTP TV", 12f, C.DIM, bold = true))
        title = label("All channels", 22f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        titles.addView(title, lp(WRAP, WRAP).apply { topMargin = dp(2) })
        top.addView(titles, lp(0, WRAP, 1f))
        manage = pill("Manage") { startActivity(Intent(this, FavoritesActivity::class.java)) }.apply { visibility = View.GONE }
        top.addView(manage)
        col.addView(top, lp(MATCH, WRAP).apply { bottomMargin = dp(12) })

        chips = RecyclerView(this).apply { layoutManager = LinearLayoutManager(context); itemAnimator = null }
        chipAdapter = ListAdapter(
            create = {
                label("", 16f).apply {
                    layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(4) }
                    setPadding(dp(18), dp(14), dp(18), dp(14))
                    isClickable = true
                }
            },
            bind = { v, e, _ ->
                v as TextView
                val on = e.key == key
                v.text = if (tab == 1) e.label.removePrefix("★ ") else e.label
                v.setTextColor(if (on) C.FOCUS_TEXT else C.TEXT)
                v.background = if (on) rounded(Color.WHITE, dpf(14f)) else null
                v.setOnClickListener {
                    key = e.key
                    chipAdapter.notifyDataSetChanged()
                    renderGrid()
                    grid.scrollToPosition(0)
                    closeDrawer()
                }
            },
        )
        chips.adapter = chipAdapter

        empty = label("", 15f, C.DIM).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        col.addView(empty, lp(MATCH, WRAP).apply { topMargin = dp(40) })

        val span = (resources.displayMetrics.widthPixels / dp(112)).coerceIn(3, 8)
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(context, span)
            itemAnimator = null
            clipToPadding = false
            setPadding(0, 0, 0, dp(110))
            setHasFixedSize(true)
        }
        gridAdapter = ListAdapter(create = { card() }, bind = { v, ch, _ -> bindCard(v, ch) })
        grid.adapter = gridAdapter
        col.addView(grid, lp(MATCH, 0, 1f))

        // floating pill nav
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(0xF01C1C24.toInt(), dpf(32f), dp(1), 0x22FFFFFF)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            elevation = dpf(10f)
        }
        listOf("📺  Live", "★  Favorites", "⚙  Settings").forEachIndexed { i, t ->
            val tv = label(t, 15f, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(dp(18), dp(12), dp(18), dp(12)); isClickable = true
                setOnClickListener { selectTab(i) }
            }
            tabViews += tv
            nav.addView(tv)
        }
        root.addView(nav, flp(WRAP, WRAP, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(22) })

        // slide-out drawer with the categories (over everything; tap outside or Back closes it)
        drawer = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            setOnClickListener { closeDrawer() }
        }
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF121218.toInt())
            setPadding(dp(14), dp(20), dp(14), dp(12))
            isClickable = true // taps inside don't close it
            elevation = dpf(16f)
        }
        drawerPanel.addView(label("Categories", 20f, bold = true), lp(MATCH, WRAP).apply { leftMargin = dp(6); bottomMargin = dp(14) })
        drawerPanel.addView(chips, lp(MATCH, 0, 1f))
        drawer.addView(drawerPanel, flp(dp(280), MATCH, Gravity.START))
        root.addView(drawer, flp(MATCH, MATCH))
        onBackPressedDispatcher.addCallback(this, drawerBack)
        setContentView(root)
        // transparent status bar: header starts below it, pill bar floats above the gesture / nav bar
        edgeToEdge { top, bottom, left, right ->
            col.setPadding(dp(14) + left, dp(12) + top, dp(14) + right, 0)
            (nav.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(22) + bottom
            nav.requestLayout()
            grid.setPadding(0, 0, 0, dp(110) + bottom)
            drawerPanel.setPadding(dp(14) + left, dp(20) + top, dp(14), dp(12) + bottom)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.repo.channels.collect { renderAll() } }
                launch { app.repo.loading.collect { renderGrid() } }
                launch { prefs.favorites.collect { renderAll() } }
            }
        }
        Updater.checkIfStale()
        selectTab(0)
    }

    private fun selectTab(i: Int) {
        if (i == 2) { startActivity(Intent(this, SettingsActivity::class.java)); return }
        tab = i
        key = if (i == 1) "fav:" + (prefs.favorites.value.firstOrNull()?.id ?: "default") else "all"
        tabViews.forEachIndexed { j, tv ->
            val on = j == tab
            tv.setTextColor(if (on) C.FOCUS_TEXT else C.TEXT)
            tv.background = if (on) rounded(Color.WHITE, dpf(26f)) else null
        }
        manage.visibility = if (tab == 1) View.VISIBLE else View.GONE
        renderAll()
    }

    private fun renderAll() {
        val groups = prefs.favorites.value
        val entries = Lists.entries(groups).filter { if (tab == 1) it.isFav else !it.isFav }
        if (entries.none { it.key == key }) key = entries.firstOrNull()?.key ?: "all"
        chipAdapter.submit(entries)
        renderGrid()
    }

    private fun openDrawer() {
        chipAdapter.notifyDataSetChanged()
        drawer.visibility = View.VISIBLE
        drawer.alpha = 0f
        drawer.animate().alpha(1f).setDuration(180).start()
        drawerPanel.translationX = -dpf(280f)
        drawerPanel.animate().translationX(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        drawerBack.isEnabled = true
        chips.scrollToPosition(chipAdapter.items.indexOfFirst { it.key == key }.coerceAtLeast(0))
    }

    private fun closeDrawer() {
        drawerBack.isEnabled = false
        drawerPanel.animate().translationX(-dpf(280f)).setDuration(180).start()
        drawer.animate().alpha(0f).setDuration(180).withEndAction { drawer.visibility = View.GONE }.start()
    }

    private fun renderGrid() {
        title.text = chipAdapter.items.firstOrNull { it.key == key }?.label?.let { if (tab == 1) it.removePrefix("★ ") else it }
            ?: if (tab == 1) "Favorites" else "All channels"
        val list = Lists.channels(key, app.repo.channels.value, prefs.favorites.value)
        gridAdapter.submit(list)
        empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        empty.text = when {
            app.repo.channels.value.isEmpty() && app.repo.loading.value -> "Loading channels…"
            app.repo.channels.value.isEmpty() -> "No channels found. Check your connection or Settings → Servers."
            tab == 1 -> "No favorites here yet.\nLong-press a channel to add it."
            else -> "Nothing in this category right now."
        }
    }

    private fun card(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { setMargins(dp(4), dp(4), dp(4), dp(8)) }
        isClickable = true; isLongClickable = true
        background = focusBg(normal = C.CARD, focused = 0x33FFFFFF, radius = 14)
        setPadding(dp(8), dp(10), dp(8), dp(10))
        addView(ImageView(context).apply { tag = "logo"; scaleType = ImageView.ScaleType.FIT_CENTER }, lp(MATCH, dp(52)))
        addView(label("", 12f).apply { tag = "name"; gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp(MATCH, WRAP).apply { topMargin = dp(8) })
    }

    private fun bindCard(v: View, ch: Channel) {
        v.findViewWithTag<TextView>("name").text = (if (prefs.isFavorite(ch.id)) "★ " else "") + ch.name
        val logo = v.findViewWithTag<ImageView>("logo")
        logo.dispose()
        if (ch.logo != null) logo.load(ch.logo) { size(200, 140) } else logo.setImageDrawable(null)
        v.setOnClickListener { prefs.lastList = key; PlayerActivity.open(this, ch.id, key) }
        v.setOnLongClickListener { FavoritesActivity.quickMenu(this, ch.id, ch.name) { renderGrid() }; true }
    }

    override fun onResume() {
        super.onResume()
        renderAll()
    }
}
