package com.israk.ftptv.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.dispose
import coil.load
import com.israk.ftptv.FtpTvApp
import com.israk.ftptv.data.Channel
import com.israk.ftptv.data.Lists
import com.israk.ftptv.data.Updater
import com.israk.ftptv.player.LiveEngine
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The TV itself: full-screen live video, always playing.
 * Up/Down zap · Left/Right volume (hold Left = mute) · OK = list overlay (hold OK = favorites) · digits = channel number.
 */
class PlayerActivity : ComponentActivity(), OverlayPanel.Host {

    companion object {
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_LIST = "list"
        fun open(ctx: Context, channelId: String?, listKey: String?) {
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_CHANNEL, channelId).putExtra(EXTRA_LIST, listKey))
        }
    }

    private val app = FtpTvApp.instance
    private val prefs get() = app.prefs
    private val ui = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var isTv = true

    private lateinit var engine: LiveEngine
    private lateinit var playerView: PlayerView
    private lateinit var overlay: OverlayPanel
    private lateinit var clock: TextView
    private lateinit var banner: LinearLayout
    private lateinit var bannerNum: TextView
    private lateinit var bannerLogo: ImageView
    private lateinit var bannerName: TextView
    private lateinit var bannerSub: TextView
    private lateinit var volumeHud: TextView
    private lateinit var numberView: TextView
    private lateinit var centerMsg: TextView

    private var all: List<Channel> = emptyList()
    private var current: Channel? = null
    private var listKey = "all"
    private var pendingZap: Channel? = null
    private var wantChannel: String? = null
    private var longLeft = false
    private var longRight = false
    private var longOk = false
    private var digits = ""
    private var lastBack = 0L
    private var stopped = false
    private var softVolume = 1f
    private var softMuted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isTv = FtpTvApp.isTv(this)
        if (!isTv) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        immersive()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = PlayerView(this).apply {
            useController = false
            setShutterBackgroundColor(Color.BLACK)
            setKeepContentOnPlayerReset(true)
            isFocusable = false
            isFocusableInTouchMode = false
        }
        root.addView(playerView, flp(MATCH, MATCH))

        centerMsg = label("", 18f, C.TEXT).apply { gravity = Gravity.CENTER; setShadowLayer(8f, 0f, 2f, Color.BLACK) }
        root.addView(centerMsg, flp(WRAP, WRAP, Gravity.CENTER))

        clock = label("", 22f, Color.WHITE, bold = true).apply { setShadowLayer(10f, 0f, 2f, Color.BLACK) }
        root.addView(clock, flp(WRAP, WRAP, Gravity.TOP or Gravity.END).apply { topMargin = dp(22); rightMargin = dp(30) })

        numberView = label("", 44f, Color.WHITE, bold = true).apply {
            setShadowLayer(12f, 0f, 2f, Color.BLACK); visibility = View.GONE
            background = rounded(0x99000000.toInt(), dpf(14f)); setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        root.addView(numberView, flp(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { topMargin = dp(22); leftMargin = dp(30) })

        volumeHud = label("", 18f, Color.WHITE, bold = true).apply {
            visibility = View.GONE; gravity = Gravity.CENTER
            background = rounded(0xCC000000.toInt(), dpf(24f)); setPadding(dp(22), dp(12), dp(22), dp(12))
        }
        root.addView(volumeHud, flp(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(26) })

        banner = buildBanner()
        root.addView(banner, flp(MATCH, WRAP, Gravity.BOTTOM).apply { leftMargin = dp(30); rightMargin = dp(30); bottomMargin = dp(26) })

        overlay = OverlayPanel(this, this)
        root.addView(overlay, flp(MATCH, MATCH))
        setContentView(root)

        engine = LiveEngine(this, lifecycleScope) { s -> runOnUiThread { onEngine(s) } }
        playerView.player = engine.player

        wantChannel = intent.getStringExtra(EXTRA_CHANNEL)
        listKey = intent.getStringExtra(EXTRA_LIST) ?: prefs.lastList

        if (!isTv) setupTouch(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBack()
        })

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.repo.channels.combine(app.repo.loading) { c, l -> c to l }.collect { (list, loading) -> onChannels(list, loading) }
                }
                launch { prefs.version.collect { applyLook() } }
                launch { prefs.favorites.collect { overlay.refresh() } }
                launch {
                    Updater.available.collect { r ->
                        if (r != null) Toast.makeText(this@PlayerActivity, "FTP TV ${r.version} is available — Settings → Check for updates", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        Updater.checkIfStale()
        ui.post(clockTick)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_LIST)?.let { listKey = it }
        intent.getStringExtra(EXTRA_CHANNEL)?.let { id -> all.firstOrNull { it.id == id }?.let { playChannel(it) } ?: run { wantChannel = id } }
    }

    // ── channels / playback ──

    private fun onChannels(list: List<Channel>, loading: Boolean) {
        all = list
        if (list.isEmpty()) {
            centerMsg.text = if (loading) "Loading channels…" else "No channels found.\nCheck the network, or press OK → Settings → Servers."
            centerMsg.visibility = View.VISIBLE
            return
        }
        centerMsg.visibility = View.GONE
        val cur = current
        if (cur == null) {
            val start = wantChannel?.let { id -> list.firstOrNull { it.id == id } }
                ?: (if (prefs.startWithLast) prefs.lastChannel?.let { id -> list.firstOrNull { it.id == id } } else null)
                ?: Lists.channels(listKey, list, prefs.favorites.value).firstOrNull()
                ?: list.first()
            wantChannel = null
            playChannel(start)
        } else {
            list.firstOrNull { it.id == cur.id }?.let { current = it }
            wantChannel?.let { id -> list.firstOrNull { it.id == id }?.let { wantChannel = null; playChannel(it) } }
        }
        overlay.refresh()
    }

    private fun playChannel(ch: Channel, server: com.israk.ftptv.data.StreamRef? = null) {
        if (current != null && current?.id != ch.id) previousChannel = current?.id
        current = ch
        prefs.lastChannel = ch.id
        engine.play(ch, server)
        showBanner(ch, "Connecting…", hideAfter = 0)
    }

    private fun onEngine(s: LiveEngine.State) {
        when (s) {
            is LiveEngine.State.Connecting -> {
                if (s.ch.id != current?.id) return
                val srv = s.server ?: if (s.total > 1) "finding the fastest of ${s.total} servers" else ""
                showBanner(s.ch, "Connecting… $srv".trim(), hideAfter = 0)
            }
            is LiveEngine.State.Playing -> {
                if (s.ch.id != current?.id) return
                showBanner(s.ch, s.server + if (s.total > 1) " · ${s.total} servers" else "", hideAfter = 3500)
            }
            is LiveEngine.State.Failed -> {
                if (s.ch.id != current?.id) return
                showBanner(s.ch, "⚠ ${s.message}", hideAfter = 0)
            }
        }
    }

    private fun zapList(): List<Channel> = Lists.channels(listKey, all, prefs.favorites.value).ifEmpty { all }

    private fun zap(dir: Int) {
        val list = zapList()
        if (list.isEmpty()) return
        val base = pendingZap ?: current
        val i = list.indexOfFirst { it.id == base?.id }
        val next = if (i < 0) list.first() else list[(i + dir + list.size) % list.size]
        pendingZap = next
        showBanner(next, Lists.label(listKey, prefs.favorites.value), hideAfter = 0)
        ui.removeCallbacks(zapRun)
        ui.postDelayed(zapRun, 160)
    }

    private val zapRun = Runnable { pendingZap?.let { pendingZap = null; playChannel(it) } }

    // ── on-screen bits ──

    private fun buildBanner(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(0xD9000000.toInt(), dpf(18f))
        setPadding(dp(20), dp(14), dp(24), dp(14))
        visibility = View.GONE
        bannerNum = label("", 34f, Color.WHITE, bold = true)
        addView(bannerNum, lp(WRAP, WRAP).apply { rightMargin = dp(18) })
        bannerLogo = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; background = rounded(0x22FFFFFF, dpf(8f)); setPadding(dp(4), dp(4), dp(4), dp(4)) }
        addView(bannerLogo, lp(dp(86), dp(56)).apply { rightMargin = dp(18) })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        bannerName = label("", 24f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        bannerSub = label("", 15f, C.DIM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        col.addView(bannerName); col.addView(bannerSub, lp(WRAP, WRAP).apply { topMargin = dp(6) })
        addView(col, lp(0, WRAP, 1f))
        if (!isTv) {
            // phone: tap the screen to show this banner, then ⏮ / ⏭ to change channel
            fun nav(text: String, dir: Int) = label(text, 26f, Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = rounded(0x33FFFFFF, dpf(28f))
                isClickable = true
                setOnClickListener { zap(dir) }
            }
            addView(nav("⏮", -1), lp(dp(56), dp(56)).apply { leftMargin = dp(12) })
            addView(nav("⏭", +1), lp(dp(56), dp(56)).apply { leftMargin = dp(10) })
        }
    }

    private val hideBanner = Runnable { banner.animate().alpha(0f).setDuration(200).withEndAction { banner.visibility = View.GONE }.start() }

    private fun showBanner(ch: Channel, sub: String, hideAfter: Long) {
        bannerNum.text = ch.number.toString()
        bannerName.text = (if (prefs.isFavorite(ch.id)) "★ " else "") + ch.name
        bannerSub.text = sub
        bannerLogo.dispose()
        if (ch.logo != null) bannerLogo.load(ch.logo) { size(240, 160) } else bannerLogo.setImageDrawable(null)
        banner.animate().cancel()
        banner.alpha = 1f
        banner.visibility = View.VISIBLE
        ui.removeCallbacks(hideBanner)
        ui.postDelayed(hideBanner, if (hideAfter > 0) hideAfter else 9000)
    }

    private val clockFmt12 = SimpleDateFormat("h:mm a", Locale.US)
    private val clockFmt24 = SimpleDateFormat("HH:mm", Locale.US)
    private val clockTick = object : Runnable {
        override fun run() {
            clock.text = (if (prefs.clock24h) clockFmt24 else clockFmt12).format(Date())
            ui.postDelayed(this, 10_000)
        }
    }

    private fun applyLook() {
        clock.visibility = if (prefs.clockOn) View.VISIBLE else View.GONE
        clock.alpha = prefs.clockOpacity / 100f
        clock.text = (if (prefs.clock24h) clockFmt24 else clockFmt12).format(Date())
        playerView.resizeMode = when (prefs.aspect) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    // ── volume ──

    private val fixedVolume get() = audio.isVolumeFixed

    private fun isMuted(): Boolean = if (fixedVolume) softMuted else audio.isStreamMute(AudioManager.STREAM_MUSIC)

    private fun changeVolume(d: Int) {
        if (fixedVolume) {
            softMuted = false
            softVolume = (softVolume + d * 0.1f).coerceIn(0f, 1f)
            engine.player.volume = softVolume
        } else {
            if (isMuted()) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (d > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        }
        showVolume()
    }

    private fun onToggleMute() {
        if (fixedVolume) {
            softMuted = !softMuted
            engine.player.volume = if (softMuted) 0f else softVolume
        } else {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
        }
        showVolume()
    }

    private val hideVolume = Runnable { volumeHud.visibility = View.GONE }

    private fun showVolume() {
        val (v, max) = if (fixedVolume) (softVolume * 10).toInt() to 10
        else audio.getStreamVolume(AudioManager.STREAM_MUSIC) to audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val muted = isMuted()
        val bars = 12
        val filled = if (muted) 0 else (v * bars + max / 2) / max
        volumeHud.text = (if (muted || v == 0) "🔇  " else "🔊  ") + "▮".repeat(filled) + "▯".repeat(bars - filled) +
            (if (muted) "  Muted" else "  $v") + (if (isTv) "\nhold ◀ to ${if (muted) "unmute" else "mute"}" else "")
        volumeHud.visibility = View.VISIBLE
        ui.removeCallbacks(hideVolume)
        ui.postDelayed(hideVolume, 2600)
    }

    // ── remote control ──

    private val hideOverlay = Runnable { overlay.hide() }
    override fun onUserActivity() {
        ui.removeCallbacks(hideOverlay)
        ui.postDelayed(hideOverlay, 20_000)
    }

    private fun openOverlay() {
        if (all.isEmpty() && !app.repo.loading.value) { openSettings(); return }
        ui.removeCallbacks(hideBanner)
        banner.animate().cancel()
        banner.visibility = View.GONE // the panel covers this corner; the banner peeking through looks broken
        volumeHud.visibility = View.GONE
        overlay.show()
        onUserActivity()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (overlay.isOpen && event.action == KeyEvent.ACTION_DOWN) onUserActivity()
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (overlay.isOpen) {
            if (keyCode == KeyEvent.KEYCODE_MENU) { overlay.hide(); return true }
            // arrows must stay unhandled here: Android moves the focus inside the panel only for keys nobody consumed
            return super.onKeyDown(keyCode, event)
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { zap(+1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { zap(-1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (event.repeatCount == 0) { longLeft = false; event.startTracking() }; return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (event.repeatCount == 0) { longRight = false; event.startTracking() }; return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) { longOk = false; event.startTracking() }
                return true
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> { openSettings(); return true }
            KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV_INPUT -> { openOverlay(); return true }
            KeyEvent.KEYCODE_INFO -> { current?.let { showBanner(it, Lists.label(listKey, prefs.favorites.value), 4000) }; return true }
            KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_VOLUME_MUTE -> { onToggleMute(); return true }
            KeyEvent.KEYCODE_LAST_CHANNEL -> { previousChannel?.let { id -> all.firstOrNull { it.id == id }?.let { playChannel(it) } }; return true }
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { digit(keyCode - KeyEvent.KEYCODE_0); return true }
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> { digit(keyCode - KeyEvent.KEYCODE_NUMPAD_0); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (overlay.isOpen) return super.onKeyLongPress(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { longLeft = true; onToggleMute(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { longRight = true; openSettings(); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                longOk = true; current?.let { onFavMenu(it) }; return true
            }
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (overlay.isOpen) return super.onKeyUp(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!longLeft && !event.isCanceled) changeVolume(-1)
                longLeft = false; return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!longRight && !event.isCanceled) changeVolume(+1)
                longRight = false; return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!longOk && !event.isCanceled) { if (digits.isNotEmpty()) commitDigits() else openOverlay() }
                longOk = false; return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private val dpadKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
    )

    private var previousChannel: String? = null

    private fun digit(d: Int) {
        if (digits.length >= 3) digits = ""
        digits += d
        numberView.text = digits
        numberView.visibility = View.VISIBLE
        ui.removeCallbacks(commitRun)
        ui.postDelayed(commitRun, 1600)
    }

    private val commitRun = Runnable { commitDigits() }

    private fun commitDigits() {
        ui.removeCallbacks(commitRun)
        val n = digits.toIntOrNull()
        digits = ""
        numberView.visibility = View.GONE
        if (n != null) goToNumber(n)
    }

    private fun onBack() {
        when {
            overlay.isOpen -> overlay.hide()
            digits.isNotEmpty() -> { digits = ""; numberView.visibility = View.GONE }
            !isTv -> finish()
            System.currentTimeMillis() - lastBack < 2500 -> finish()
            else -> { lastBack = System.currentTimeMillis(); Toast.makeText(this, "Press Back again to exit", Toast.LENGTH_SHORT).show() }
        }
    }

    // ── phone: tap = list, swipe up/down = channel, swipe left/right = volume ──

    // ── phone gestures (TV never calls this): tap = banner, hold = channel list,
    //    swipe up/down on the right = volume, on the left = brightness ──

    private var brightness = -1f

    private fun setupTouch(root: FrameLayout) {
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        var mode = 0 // 0 undecided, 1 volume, 2 brightness
        var startVol = 0f
        var startBright = 0.5f
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean { mode = 0; return true }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (overlay.isOpen) { overlay.hide(); return true }
                if (banner.visibility == View.VISIBLE) hideBanner.run()
                else current?.let { showBanner(it, Lists.label(listKey, prefs.favorites.value), 5000) }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (mode == 0 && !overlay.isOpen) openOverlay()
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (e1 == null || overlay.isOpen) return false
                val totalY = e1.y - e2.y // up = positive
                if (mode == 0) {
                    if (abs(totalY) < slop || abs(totalY) < abs(e2.x - e1.x)) return false
                    mode = if (e1.x > root.width / 2f) 1 else 2
                    startVol = currentVolumeFraction()
                    startBright = currentBrightness()
                }
                // a swipe over 60% of the screen height goes from 0 to full
                val delta = totalY / (root.height * 0.6f)
                if (mode == 1) setVolumeFraction(startVol + delta) else setBrightness(startBright + delta)
                return true
            }
        })
        root.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }
    }

    private fun currentVolumeFraction(): Float =
        if (fixedVolume) (if (softMuted) 0f else softVolume)
        else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

    private fun setVolumeFraction(f: Float) {
        val v = f.coerceIn(0f, 1f)
        if (fixedVolume) {
            softMuted = false; softVolume = v; engine.player.volume = v
        } else {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = (v * max).roundToInt()
            if (target != audio.getStreamVolume(AudioManager.STREAM_MUSIC) || isMuted()) {
                if (isMuted() && target > 0) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
        }
        showVolume()
    }

    private fun currentBrightness(): Float {
        if (brightness >= 0f) return brightness
        val sys = runCatching { android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128)
        return (sys / 255f).coerceIn(0.01f, 1f)
    }

    private fun setBrightness(f: Float) {
        brightness = f.coerceIn(0.01f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = brightness } // this screen only, not the phone setting
        val bars = 12
        val filled = (brightness * bars).roundToInt()
        volumeHud.text = "☀  " + "▮".repeat(filled) + "▯".repeat(bars - filled) + "  ${(brightness * 100).roundToInt()}%"
        volumeHud.visibility = View.VISIBLE
        ui.removeCallbacks(hideVolume)
        ui.postDelayed(hideVolume, 1500)
    }

    // ── OverlayPanel.Host ──

    override fun channels() = all
    override fun currentChannel() = current
    override fun currentList() = listKey

    override fun onPick(listKey: String, ch: Channel) {
        this.listKey = listKey
        prefs.lastList = listKey
        overlay.hide()
        if (ch.id != current?.id) playChannel(ch)
        else showBanner(ch, Lists.label(listKey, prefs.favorites.value), 3000)
    }

    private fun onFavMenu(ch: Channel) = FavoritesActivity.quickMenu(this, ch.id, ch.name) {
        overlay.refresh()
        if (current?.id == ch.id && banner.visibility == View.VISIBLE) bannerName.text = (if (prefs.isFavorite(ch.id)) "★ " else "") + ch.name
    }

    /** Hold OK on a channel in the list: play it from a server of your choice, this time only (next time it's automatic again). */
    override fun onServerMenu(ch: Channel) {
        val order = app.repo.ordered(ch)
        if (order.isEmpty()) return
        val playing = if (ch.id == current?.id) engine.active else null
        val names = listOf("⚡ Automatic (fastest)") + order.mapIndexed { i, r ->
            "${i + 1}. " + app.repo.sourceTitle(r.sourceId) + (if (r == playing) "   ▶ playing" else "")
        }
        val d = dialog().setTitle("${ch.number}  ${ch.name} — server")
            .setItems(names.toTypedArray()) { _, i ->
                overlay.hide()
                val pick = if (i == 0) null else order[i - 1]
                if (ch.id == current?.id) {
                    if (pick == null) engine.retry() else engine.useServer(pick)
                } else playChannel(ch, pick)
            }
            .setNegativeButton("Cancel", null)
            .create()
        d.setOnShowListener {
            // hold OK on a server: move it to another channel, or make a new channel from it
            fun serverTools(pos: Int): Boolean {
                if (pos <= 0) return false
                d.dismiss()
                ServerTools.actions(this, order[pos - 1], ch) { overlay.refresh() }
                return true
            }
            d.listView?.setOnItemLongClickListener { _, _, pos, _ -> serverTools(pos) } // touch
            // remote: holding OK repeats the key — act on the first repeat (the list's long-click timer isn't reliable on TV)
            d.listView?.setOnKeyListener { lv, code, ev ->
                val confirm = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                if (confirm && ev.action == KeyEvent.ACTION_DOWN && (ev.repeatCount == 1 || ev.isLongPress)) {
                    serverTools((lv as android.widget.ListView).selectedItemPosition)
                } else confirm && ev.repeatCount > 0
            }
        }
        d.show()
        if (!isTv) Toast.makeText(this, "Long-press a server to move it or make a new channel", Toast.LENGTH_SHORT).show()
    }

    /**
     * "Channel number" in the list (the Mi remote has no number keys): type a number or part of a name.
     * Matches show live below the box; OK on one plays it, Go plays the first match.
     */
    override fun onNumberEntry() {
        var matches: List<Channel> = all
        fun filter(q: String): List<Channel> {
            val t = q.trim()
            if (t.isEmpty()) return all
            val n = t.toIntOrNull()
            return if (n != null) all.filter { it.number.toString().startsWith(t) }.sortedBy { it.number }
            else all.filter { it.name.contains(t, ignoreCase = true) }
                .sortedWith(compareBy({ !it.name.startsWith(t, ignoreCase = true) }, { it.number }))
        }
        val input = android.widget.EditText(this).apply {
            hint = "Number or name, e.g. 77 or Somoy"
            setSingleLine(true)
            textSize = 22f
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
        }
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, all.map { "${it.number}   ${it.name}" }.toMutableList())
        val listView = android.widget.ListView(this).apply { this.adapter = adapter }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input, lp(MATCH, WRAP))
            addView(listView, lp(MATCH, dp(280)).apply { topMargin = dp(8) })
        }
        val d = dialog().setTitle("Go to channel").setView(box)
            .setPositiveButton("Go") { _, _ ->
                val t = input.text.toString().trim()
                val exact = t.toIntOrNull()?.let { n -> all.firstOrNull { it.number == n } }
                when {
                    exact != null -> goToNumber(exact.number)
                    t.toIntOrNull() != null -> goToNumber(t.toInt())
                    matches.isNotEmpty() -> pickFromSearch(matches.first())
                    else -> Toast.makeText(this, "No channel matches “$t”", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                matches = filter(s?.toString().orEmpty())
                adapter.clear(); adapter.addAll(matches.map { "${it.number}   ${it.name}" }); adapter.notifyDataSetChanged()
            }
        })
        input.setOnEditorActionListener { _, _, _ -> d.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.performClick(); true }
        listView.setOnItemClickListener { _, _, pos, _ -> matches.getOrNull(pos)?.let { d.dismiss(); pickFromSearch(it) } }
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        d.show()
        input.requestFocus()
    }

    private fun pickFromSearch(ch: Channel) {
        overlay.hide()
        listKey = "all"; prefs.lastList = listKey
        playChannel(ch)
    }

    private fun goToNumber(n: Int) {
        val ch = all.firstOrNull { it.number == n } ?: all.filter { n < it.number }.minByOrNull { it.number }
        if (ch == null) { Toast.makeText(this, "No channel $n", Toast.LENGTH_SHORT).show(); return }
        overlay.hide()
        listKey = "all"; prefs.lastList = listKey
        playChannel(ch)
    }

    private fun openSettings() { overlay.hide(); startActivity(Intent(this, SettingsActivity::class.java)) }

    // ── lifecycle ──

    override fun onStart() {
        super.onStart()
        immersive()
        if (stopped) { stopped = false; current?.let { engine.play(it) } }
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        engine.player.stop()
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        engine.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }
}
