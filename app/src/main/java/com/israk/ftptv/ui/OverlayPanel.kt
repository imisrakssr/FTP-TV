package com.israk.ftptv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.israk.ftptv.FtpTvApp
import com.israk.ftptv.data.Channel
import com.israk.ftptv.data.Lists

/**
 * The see-through panel OK opens over the playing video: categories on the left (with "Channel number"
 * on top), that list's channels on the right with the current one centred, so previous/next sit right above/below.
 *
 * D-pad: ◀ from a channel → its category · ▶ or OK on a category → first channel of it · ▲ on the first
 * channel stays there · hold OK on a channel → server menu for that channel.
 */
@SuppressLint("ViewConstructor")
class OverlayPanel(context: Context, private val host: Host) : FrameLayout(context) {

    interface Host {
        fun channels(): List<Channel>
        fun currentChannel(): Channel?
        fun currentList(): String
        fun onPick(listKey: String, ch: Channel)
        fun onServerMenu(ch: Channel)
        fun onNumberEntry()
        fun onUserActivity()
    }

    private companion object {
        const val NUMBER_KEY = "#number"
    }

    private val app = FtpTvApp.instance
    private val cats = RecyclerView(context)
    private val list = RecyclerView(context)
    private val header = context.label("", 20f, bold = true)
    private val sub = context.label("", 13f, C.DIM)
    private var shownKey = "all"
    private var shownChannels: List<Channel> = emptyList()
    /** True while the panel is opening: Android may hand focus to the first category on its own, which must not switch the list. */
    private var settling = false
    private var longFired = false
    private val catAdapter: ListAdapter<Lists.Entry>
    private val chAdapter: ListAdapter<Channel>

    // switching the channel list while the user holds ▼ in the categories is done once the focus rests
    private var pendingKey: String? = null
    private val switchList = Runnable { pendingKey?.let { k -> pendingKey = null; if (isOpen) safely { showList(k, keepFocus = true) } } }

    init {
        visibility = GONE
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        isFocusable = false
        isClickable = true // swallow touches meant for the video below
        setOnClickListener { hide() }

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xF2000000.toInt(), 0xD9000000.toInt(), 0x00000000))
            setPadding(context.dp(24), context.dp(20), context.dp(60), context.dp(16))
            isClickable = true
            isFocusable = false
        }
        addView(panel, flp(WRAP, MATCH, Gravity.START))

        // ── categories ──
        catAdapter = ListAdapter(
            create = { _ ->
                context.label("", 16f).apply {
                    layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { bottomMargin = context.dp(4) }
                    setPadding(context.dp(14), context.dp(11), context.dp(14), context.dp(11))
                    setTextColor(focusText())
                    background = context.focusBg(selected = 0x40FFFFFF)
                    isFocusable = true; isClickable = true
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                }
            },
            bind = { v, e, _ ->
                v as TextView
                v.text = e.label
                v.isSelected = e.key == shownKey
                v.setOnFocusChangeListener { _, f ->
                    if (f && !settling) {
                        host.onUserActivity()
                        if (e.key != NUMBER_KEY) { pendingKey = e.key; removeCallbacks(switchList); postDelayed(switchList, 140) }
                    }
                }
                v.setOnClickListener { if (e.key == NUMBER_KEY) host.onNumberEntry() else openCategory(e.key) }
                v.setOnKeyListener { _, code, ev ->
                    if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { if (e.key != NUMBER_KEY) openCategory(e.key); true }
                        KeyEvent.KEYCODE_DPAD_LEFT -> true
                        KeyEvent.KEYCODE_DPAD_UP -> { val p = cats.getChildAdapterPosition(v); if (p > 0) moveFocus(cats, p - 1); true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> { val p = cats.getChildAdapterPosition(v); if (p >= 0 && p < catAdapter.itemCount - 1) moveFocus(cats, p + 1); true }
                        else -> false
                    }
                }
            },
        )
        cats.layoutManager = LinearLayoutManager(context)
        cats.adapter = catAdapter
        cats.itemAnimator = null
        panel.addView(cats, lp(context.dp(230), MATCH))

        // ── channels ──
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(right, lp(context.dp(400), MATCH).apply { leftMargin = context.dp(18) })
        right.addView(header, lp(MATCH, WRAP))
        right.addView(sub, lp(MATCH, WRAP).apply { topMargin = context.dp(4); bottomMargin = context.dp(10) })

        chAdapter = ListAdapter(create = { channelRow(it) }, bind = { v, ch, _ -> bindChannel(v, ch) })
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = chAdapter
        list.itemAnimator = null
        list.setItemViewCacheSize(6)
        list.recycledViewPool.setMaxRecycledViews(0, 24)
        right.addView(list, lp(MATCH, 0, 1f))
    }

    private fun channelRow(parent: ViewGroup): View {
        val ctx = parent.context
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = RecyclerView.LayoutParams(MATCH, ctx.dp(54)).apply { bottomMargin = ctx.dp(3) }
            setPadding(ctx.dp(10), 0, ctx.dp(12), 0)
            background = ctx.focusBg(selected = 0x33E50914)
            isFocusable = true; isClickable = true; isLongClickable = true
            addView(ctx.label("", 15f, C.DIM, bold = true).apply { tag = "num"; gravity = Gravity.END; followFocus() }, lp(ctx.dp(44), WRAP))
            addView(ImageView(ctx).apply {
                tag = "logo"; scaleType = ImageView.ScaleType.FIT_CENTER
                background = rounded(0x22FFFFFF, ctx.dpf(6f)); setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
            }, lp(ctx.dp(56), ctx.dp(38)).apply { leftMargin = ctx.dp(10); rightMargin = ctx.dp(12) })
            addView(ctx.label("", 17f).apply { tag = "name"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; followFocus() }, lp(0, WRAP, 1f))
            addView(ctx.label("", 13f, C.DIM).apply { tag = "meta"; followFocus() }, lp(WRAP, WRAP))
        }
    }

    private fun TextView.followFocus() {
        isDuplicateParentStateEnabled = true
        setTextColor(focusText(currentTextColor))
    }

    private fun bindChannel(v: View, ch: Channel) {
        val cur = host.currentChannel()?.id == ch.id
        v.isSelected = cur
        v.findViewWithTag<TextView>("num").text = ch.number.toString()
        v.findViewWithTag<TextView>("name").text = (if (cur) "▶ " else "") + ch.name
        v.findViewWithTag<TextView>("meta").text = buildString {
            if (app.prefs.isFavorite(ch.id)) append("★ ")
            if (ch.streams.size > 1) append("${ch.streams.size} srv")
        }
        val logo = v.findViewWithTag<ImageView>("logo")
        logo.dispose() // a recycled row must not finish loading the previous channel's logo
        if (ch.logo != null) logo.load(ch.logo) { size(160, 110) } else logo.setImageDrawable(null)
        v.setOnClickListener { host.onPick(shownKey, ch) }
        v.setOnLongClickListener { if (!longFired) host.onServerMenu(ch); true } // touch long-press (phone)
        v.setOnFocusChangeListener { _, f -> if (f) host.onUserActivity() }
        v.setOnKeyListener { _, code, ev ->
            val confirm = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
            // hold OK = the remote repeats the key: open the server menu on the first repeat (Android's own
            // long-click timer misses some remotes and adb's long press), and swallow the rest + the release
            if (confirm) {
                if (ev.action == KeyEvent.ACTION_DOWN && (ev.repeatCount == 1 || (ev.isLongPress && !longFired))) {
                    longFired = true; v.isPressed = false; host.onServerMenu(ch); return@setOnKeyListener true
                }
                if (longFired) { if (ev.action == KeyEvent.ACTION_UP) longFired = false; return@setOnKeyListener true }
                return@setOnKeyListener false
            }
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val p = list.getChildAdapterPosition(v)
            when (code) {
                // moved by hand: when ▼ is held, the next row may not exist yet and Android's own focus
                // search then jumps out of the list (to the categories). First / last row stay put.
                KeyEvent.KEYCODE_DPAD_UP -> { if (p > 0) moveFocus(list, p - 1); true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { if (p >= 0 && p < chAdapter.itemCount - 1) moveFocus(list, p + 1); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_LEFT -> { focusCategory(); true }
                else -> false
            }
        }
    }

    val isOpen get() = visibility == VISIBLE

    fun show() {
        settling = true
        pendingKey = null
        removeCallbacks(switchList)
        catAdapter.submit(entries())
        // open on the list the user is watching from; if the playing channel isn't in it (e.g. reached by number), on All
        val cur = host.currentChannel()
        var key = host.currentList()
        if (cur != null && Lists.channels(key, host.channels(), app.prefs.favorites.value).none { it.id == cur.id }) key = "all"
        showList(key, keepFocus = false)
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        visibility = VISIBLE
        alpha = 0f
        animate().alpha(1f).setDuration(120).start()
        focusCurrentOrFirst()
    }

    fun hide() {
        if (!isOpen) return
        removeCallbacks(switchList)
        // block focus first, so clearing it can't land on another row of the panel that's going away
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        findFocus()?.clearFocus()
        animate().cancel()
        visibility = GONE
    }

    /** Re-binds after favorites changes, keeping focus where it is. */
    fun refresh() {
        if (!isOpen) return
        safely {
            catAdapter.submit(entries())
            val focusedPos = list.focusedChild?.let { list.getChildAdapterPosition(it) } ?: -1
            showList(shownKey, keepFocus = true)
            if (focusedPos >= 0) list.post { list.findViewHolderForAdapterPosition(focusedPos.coerceAtMost(chAdapter.itemCount - 1))?.itemView?.requestFocus() }
        }
    }

    private fun entries() = listOf(Lists.Entry(NUMBER_KEY, "🔍  Find channel (number or name)")) + Lists.entries(app.prefs.favorites.value)

    /** Never touch a list while it is laying itself out (holding ▼ fast-scrolls); try again a frame later. */
    private fun safely(block: () -> Unit) {
        if (cats.isComputingLayout || list.isComputingLayout) post { safely(block) } else block()
    }

    private fun showList(key: String, keepFocus: Boolean) {
        val groups = app.prefs.favorites.value
        val chs = Lists.channels(key, host.channels(), groups)
        val changed = key != shownKey || chs != shownChannels
        shownKey = key
        shownChannels = chs
        header.text = Lists.label(key, groups)
        sub.text = when {
            chs.isEmpty() && key.startsWith("fav:") -> "Empty — hold OK while watching a channel to add it here"
            chs.isEmpty() -> "No channels here right now"
            else -> "${chs.size} channels · hold OK on a channel to pick its server"
        }
        for (i in 0 until cats.childCount) {
            val c = cats.getChildAt(i)
            val pos = cats.getChildAdapterPosition(c)
            if (pos >= 0) c.isSelected = catAdapter.items.getOrNull(pos)?.key == key
        }
        if (changed) {
            list.stopScroll()
            chAdapter.submit(chs)
            val idx = chs.indexOfFirst { it.id == host.currentChannel()?.id }
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx.coerceAtLeast(0), centreOffset())
        } else if (!keepFocus) chAdapter.notifyDataSetChanged()
    }

    /** ▶ / OK on a category: show it and put the focus on its first channel. */
    private fun openCategory(key: String) {
        removeCallbacks(switchList); pendingKey = null
        safely {
            showList(key, keepFocus = true)
            if (shownChannels.isEmpty()) return@safely
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(0, 0)
            list.post { list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
        }
    }

    private fun moveFocus(rv: RecyclerView, target: Int) {
        val vh = rv.findViewHolderForAdapterPosition(target)
        if (vh != null) { vh.itemView.requestFocus(); return }
        rv.scrollToPosition(target)
        rv.post { rv.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
    }

    private fun focusCategory() {
        val i = catAdapter.items.indexOfFirst { it.key == shownKey }.coerceAtLeast(0)
        cats.scrollToPosition(i)
        cats.post { cats.findViewHolderForAdapterPosition(i)?.itemView?.requestFocus() }
    }

    private fun focusCurrentOrFirst() {
        val idx = shownChannels.indexOfFirst { it.id == host.currentChannel()?.id }.coerceAtLeast(0)
        if (shownChannels.isEmpty()) {
            post {
                cats.findViewHolderForAdapterPosition(catAdapter.items.indexOfFirst { it.key == shownKey }.coerceAtLeast(0))?.itemView?.requestFocus() ?: cats.requestFocus()
                settling = false
            }
            return
        }
        focusRow(idx, attempts = 8)
    }

    /** Offset that puts a row in the middle of the list (works before the list has been measured, too). */
    private fun centreOffset(): Int {
        val h = if (list.height > 0) list.height else resources.displayMetrics.heightPixels - context.dp(110)
        return ((h - context.dp(57)) / 2).coerceAtLeast(0)
    }

    /**
     * Scroll the playing channel to the middle and give it the focus. Retried for a few frames: right after the panel
     * becomes visible the row may not exist yet, and while it doesn't, Android hands the focus to the first category
     * on its own (that used to switch the list to Favorites). Category focus is ignored until this is done.
     */
    private fun focusRow(idx: Int, attempts: Int) {
        val vh = list.findViewHolderForAdapterPosition(idx)
        if (vh != null && list.height > 0) {
            vh.itemView.requestFocus()
            postDelayed({ settling = false }, 250)
            return
        }
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, centreOffset())
        if (attempts <= 0) { list.requestFocus(); postDelayed({ settling = false }, 250); return }
        list.postOnAnimation { focusRow(idx, attempts - 1) }
    }
}
