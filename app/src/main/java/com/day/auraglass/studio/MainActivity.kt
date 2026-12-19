package com.day.auraglass.studio

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.day.auraglass.CrashGuard
import com.day.auraglass.core.graphics.Glyph as G
import com.day.auraglass.LiveIsland
import com.day.auraglass.core.Subscription
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.overlay.IslandStatus
import com.day.auraglass.overlay.IslandView
import com.day.auraglass.settings.AuraConfig
import com.day.auraglass.settings.AuraSettings
import com.day.auraglass.settings.IslandThemes
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * AuraGlass Studio: a living aurora background, a self-playing mirror of the real island
 * (real shader, real springs), and glass cards that spring in. Every setting is live.
 */
class MainActivity : Activity() {

    private val white70 = Ui.WHITE70
    private val white45 = Ui.WHITE45
    private val green = 0xFF30D158.toInt()
    private val amber = 0xFFFFB340.toInt()
    // Midnight glass: one confident blue for buttons, switches and sliders.
    private val accent = Ui.BLUE
    private val accentInk = Color.WHITE

    private val preview = ActivityOrchestrator().apply {
        rankOf = { k -> AuraSettings.config.value.ranks[k] ?: k.defaultRank }
        isKindEnabled = { k -> k !in AuraSettings.config.value.disabledKinds }
    }
    private val subscriptions = ArrayList<Subscription>()
    private var aurora: AuroraView? = null
    private var showcase: Showcase? = null
    private var caption: TextView? = null
    private var autoChip: TextView? = null
    private var statusDot: View? = null
    private var statusText: TextView? = null
    private var scenario: DemoScenario? = DemoScenario.SPLIT
    private var showcaseWanted = false
    private val scenarioChips = HashMap<DemoScenario, TextView>()
    private var setupBox: LinearLayout? = null
    private var setupTitle: TextView? = null
    private var priorityBox: LinearLayout? = null
    private var appsBox: LinearLayout? = null
    private var appsToggle: TextView? = null
    private var appsLoaded = false
    private var lastPriorityKey = ""
    private var cardIndex = 0

    private fun dp(v: Float) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        try {
            AuraSettings.init(this)
            buildUi()
        } catch (t: Throwable) {
            showFatal(t)
        }
    }

    override fun onResume() {
        super.onResume()
        aurora?.running = true
        if (showcaseWanted) showcase?.start()
        safely { renderSetup(); renderStatus() }
        Updates.check(this, force = false) { info -> showUpdate(info) }
        // Ask once for notifications, so update alerts can reach you outside the app.
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val p = getSharedPreferences("pulse_updates", MODE_PRIVATE)
            if (!p.getBoolean("asked_notif", false)) {
                p.edit().putBoolean("asked_notif", true).apply()
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 41)
            }
        }
    }

    /** Empty until GitHub has a newer Pulse; then an "Update available" card sits on Home. */
    private val updateSlot by lazy { LinearLayout(this).apply { orientation = LinearLayout.VERTICAL } }

    private fun showUpdate(info: Updates.Info?) {
        updateSlot.removeAllViews()
        if (info == null || isFinishing) return
        val c = card(
            if (Updates.isMajor(this, info)) "Major update · Pulse ${info.versionName}" else "Update available · ${info.versionName}",
            info.notes.ifBlank { "A new version of Pulse is ready." },
        )
        c.addView(pill("Update", filled = true) {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.apk)))
            }.onFailure { Toast.makeText(this, "Couldn't open the download", Toast.LENGTH_SHORT).show() }
        })
        if (info.video.startsWith("http")) c.addView(pill("▶  Watch the video", filled = false) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(info.video))) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        updateSlot.addView(c)
    }

    override fun onPause() {
        aurora?.running = false
        showcase?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        showcase?.stop()
        subscriptions.forEach { it.cancel() }
        subscriptions.clear()
        super.onDestroy()
    }

    private inline fun safely(block: () -> Unit) {
        try { block() } catch (t: Throwable) { Log.e("AuraGlass", "UI", t) }
    }

    // ── Layout ─────────────────────────────────────────────────────────
    private val pages = ArrayList<ScrollView>()
    private val pageContents = ArrayList<LinearLayout>()
    private val tabLabels = ArrayList<TextView>()
    private var tabIndicator: View? = null
    private var currentPage = 0

    private fun buildUi() {
        val root = FrameLayout(this).apply { setBackgroundColor(Ui.BG_BOTTOM) }
        // Drawn once (no per-frame shader), so scrolling stays smooth.
        root.addView(MidnightBackground(this), FrameLayout.LayoutParams(-1, -1))

        fun page(vararg views: () -> View?): ScrollView {
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(12f), dp(16f), dp(120f))
                clipChildren = false
                clipToPadding = false
            }
            views.forEach { make -> make()?.let { content.addView(it) } }
            pageContents += content
            return ScrollView(this).apply {
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                clipToPadding = false
                addView(content)
            }
        }
        val crash = CrashGuard.read(this)
        pages += page({ crash?.let { crashBanner(it) } }, { updateSlot }, { hero() }, { statusCard() }, { statTiles() },
            { videoCard() }, { mirrorCard() }, { setupCard() }, { shortcutsCard() })
        pages += page({ sectionHeader("Customize", "Shape the island to your taste.") }, { miniMirror() },
            { sectionLabel("Island") }, { islandNavCard() }, { sectionLabel("Display") }, { customizeCard() })
        pages += page({ sectionHeader("Activities", "Turn activities on, and make each one yours.") }, { activeCard() },
            { sectionLabel("All activities") }, { activitiesListCard() }, { sectionLabel("Galaxy Watch") }, { watchCard() })
        pages += page({ sectionHeader("Settings", "How Pulse behaves around the rest of your phone.") },
            { sectionLabel("Behaviour") }, { behaviourCard() }, { sectionLabel("Performance") }, { qualityCard() }, { screenCard() },
            { sectionLabel("Apps") }, { appsCard() }, { sectionLabel("Help") }, { feedbackCard() }, { sectionLabel("About") }, { aboutCard() })
        pages.forEachIndexed { i, pg ->
            pg.visibility = if (i == 0) View.VISIBLE else View.GONE
            root.addView(pg, FrameLayout.LayoutParams(-1, -1))
        }

        rootFrame = root
        val nav = buildTabBar()
        navBar = nav
        root.addView(nav, FrameLayout.LayoutParams(-1, dp(64f), Gravity.BOTTOM).apply {
            setMargins(dp(40f), 0, dp(40f), dp(14f))
        })

        // Android 15 draws edge-to-edge: keep content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            insetTop = bars.top
            insetBottom = bars.bottom
            pageContents.forEach { it.setPadding(dp(16f), bars.top + dp(12f), dp(16f), bars.bottom + dp(110f)) }
            (nav.layoutParams as FrameLayout.LayoutParams).bottomMargin = bars.bottom + dp(12f)
            nav.requestLayout()
            insets
        }
        setContentView(root)

        subscriptions += AuraSettings.config.observe { cfg ->
            preview.refresh()
            safely { renderPriority(cfg) }
        }
        showcase = Showcase(this, preview) { setCaption(it) }
        DemoScenarios.load(this, preview, DemoScenario.SPLIT)
        setCaption("Tap the island · hold to open · pull down · swipe")
    }

    private fun sectionHeader(title: String, sub: String): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4f), dp(6f), dp(4f), dp(2f))
        }
        col.addView(text(title, 34f, Color.WHITE, weight = 700).apply { letterSpacing = -0.025f })
        col.addView(text(sub, 14f, white70).apply { setPadding(0, dp(2f), 0, dp(4f)) })
        Motion.enter(col, cardIndex++)
        return col
    }

    /** A smaller live mirror for the Style tab, so every slider shows its effect immediately. */
    private fun miniMirror(): View {
        val c = card(null, null)
        val phone = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF4B2C8F.toInt(), 0xFF173E73.toInt(), 0xFF0B1220.toInt()),
            ).apply { cornerRadius = dp(22f).toFloat() }
            clipToOutline = true
        }
        try {
            phone.addView(IslandView(this, preview, previewMode = true), FrameLayout.LayoutParams(-1, -1))
        } catch (t: Throwable) {
            Log.e("AuraGlass", "Mini mirror", t)
        }
        c.addView(phone, LinearLayout.LayoutParams(-1, dp(230f)))
        return c
    }

    private val tabIcons = ArrayList<TabIcon>()

    /** Floating glass tab bar with drawn icons; a blue-lit pill springs between tabs. */
    private fun buildTabBar(): View {
        val bar = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF0161D33.toInt(), 0xF00B1020.toInt())).apply {
                cornerRadius = dp(33f).toFloat()
                setStroke(dp(1f), 0x26FFFFFF)
            }
            elevation = dp(10f).toFloat()
        }
        val indicator = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x553D7BFF, 0x332453E8)).apply {
                cornerRadius = dp(26f).toFloat()
                setStroke(dp(1f), 0x553D7BFF)
            }
        }
        tabIndicator = indicator
        bar.addView(indicator, FrameLayout.LayoutParams(0, -1).apply { setMargins(0, dp(7f), 0, dp(7f)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val arts = listOf<(android.graphics.Canvas, Float, Float, Float, android.graphics.Paint) -> Unit>(
            { c, x, y, sz, p -> TabArt.home(c, x, y, sz, p) },
            { c, x, y, sz, p -> TabArt.sparkle(c, x, y, sz, p) },
            { c, x, y, sz, p -> TabArt.grid(c, x, y, sz, p) },
            { c, x, y, sz, p -> TabArt.gear(c, x, y, sz, p) },
        )
        val names = listOf("Home", "Style", "Activities", "Settings")
        arts.forEachIndexed { i, art ->
            val icon = TabIcon(this, art).apply {
                active = if (i == 0) 1f else 0f
                contentDescription = names[i]
                isClickable = true
                setOnClickListener { showPage(i) }
            }
            Motion.pressable(icon)
            tabIcons += icon
            row.addView(icon, LinearLayout.LayoutParams(0, -1, 1f))
        }
        bar.addView(row, FrameLayout.LayoutParams(-1, -1))
        bar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val w = v.width / 4
            val lp = indicator.layoutParams as FrameLayout.LayoutParams
            if (lp.width != w - dp(12f)) {
                lp.width = w - dp(12f)
                lp.leftMargin = dp(6f)
                indicator.layoutParams = lp
                indicator.translationX = (currentPage * w).toFloat()
            }
        }
        return bar
    }

    private fun showPage(index: Int) {
        if (index == currentPage || index !in pages.indices) return
        val dir = if (index > currentPage) 1 else -1
        val out = pages[currentPage]
        val inn = pages[index]
        val shift = dp(48f).toFloat()
        out.animate().translationX(-dir * shift).alpha(0f).setDuration(160L).withEndAction {
            out.visibility = View.GONE
            out.translationX = 0f
            out.alpha = 1f
        }.start()
        inn.visibility = View.VISIBLE
        inn.alpha = 0f
        inn.translationX = dir * shift
        inn.animate().translationX(0f).alpha(1f).setDuration(650L).setInterpolator(Motion.soft).start()
        pageContents[index].let { content -> for (i in 0 until content.childCount) Motion.enter(content.getChildAt(i), i) }
        // Tab pill springs over with a little overshoot; labels cross-fade weight and colour.
        val w = (tabIndicator?.parent as? View)?.width?.div(4) ?: 0
        tabIndicator?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        tabIndicator?.animate()?.translationX((index * w).toFloat())?.setDuration(620L)?.setInterpolator(Motion.spring)?.start()
        tabIndicator?.animate()?.scaleY(0.86f)?.setDuration(90L)?.withEndAction {
            tabIndicator?.animate()?.scaleY(1f)?.setDuration(500L)?.setInterpolator(Motion.spring)?.start()
        }?.start()
        tabIcons.forEachIndexed { i, t ->
            val from = t.active
            val to = if (i == index) 1f else 0f
            android.animation.ValueAnimator.ofFloat(from, to).apply {
                duration = 380L
                addUpdateListener { t.active = it.animatedValue as Float }
                start()
            }
        }
        currentPage = index
    }

    private fun showFatal(t: Throwable) {
        Log.e("AuraGlass", "Studio failed to start", t)
        val trace = Log.getStackTraceString(t)
        val tv = TextView(this).apply {
            text = "Pulse hit an error while opening.\nTap here to email it to $SUPPORT_EMAIL.\n\n$trace"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(dp(20f), dp(60f), dp(20f), dp(40f))
            setOnClickListener { emailDeveloper("Pulse crash report", trace) }
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFF1A0508.toInt()); addView(tv) })
    }

    private fun copy(s: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("AuraGlass error", s))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    /** Hidden: lists what every live notification contains, with a Copy button. */
    private fun showDiagnostics() {
        val report = com.day.auraglass.overlay.IslandNotificationListener.instance?.diagnose()
            ?: "Notification access is off — turn it on in Setup first."
        val tv = TextView(this).apply {
            text = report; setTextColor(0xFFE5E5EA.toInt()); textSize = 11f; setTextIsSelectable(true)
            setPadding(dp(18f), dp(12f), dp(18f), dp(12f)); typeface = android.graphics.Typeface.MONOSPACE
        }
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Diagnostics")
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton("Copy") { _, _ -> copy(report) }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Ideas and bug reports go straight to the developer by email. */
    private fun feedbackCard(): View {
        val c = card("Ideas & bugs", "Got a feature idea or found a bug? Email $SUPPORT_EMAIL")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Suggest a feature", filled = true) { emailDeveloper("Pulse feature idea", "") }, gap())
        c.addView(pill("Check for updates", filled = false) {
            Toast.makeText(this, "Checking…", Toast.LENGTH_SHORT).show()
            Updates.check(this, force = true) { info ->
                showUpdate(info)
                Toast.makeText(this, if (info == null) "Pulse is up to date" else "Update ${info.versionName} available — see Home", Toast.LENGTH_LONG).show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) })
        row.addView(pill("Report a bug", filled = false) {
            emailDeveloper("Pulse bug report · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}", "What happened:\n\n\n" + bugDetails())
        }, gap())
        c.addView(row)
        return c
    }

    private fun versionName(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""

    /** Everything needed to fix a bug on someone else's phone, attached to every report automatically. */
    private fun bugDetails(): String {
        val sb = StringBuilder("──── Details for the developer (sent automatically) ────\n")
        sb.append("Phone: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (SDK ${android.os.Build.VERSION.SDK_INT}) · Pulse ${versionName()}\n")
        sb.append("Accessibility on: ${Permissions.accessibilityEnabled(this)} · Notification access: ${Permissions.notificationAccess(this)} · Battery unrestricted: ${Permissions.batteryUnrestricted(this)}\n")
        sb.append("Status: ${com.day.auraglass.overlay.IslandStatus.text.value}\n")
        val cfg = AuraSettings.config.value
        sb.append("Settings: alwaysOn=${cfg.alwaysOn} idle=${cfg.idleStyle} lockscreen=${cfg.showOnLockscreen} hideFullscreen=${cfg.hideInFullscreen} offset=${cfg.offsetX},${cfg.offsetY} hiddenApps=${cfg.hiddenApps.size} styles=${cfg.styles}\n")
        runCatching {
            val d = getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
            sb.append("Cutout: ${d?.cutout?.boundingRects} · screen ${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} @${resources.displayMetrics.density}\n")
        }
        sb.append(com.day.auraglass.overlay.OverlayController.current?.debugLayout() ?: "Layout: overlay not running").append("\n")
        val diag = com.day.auraglass.overlay.IslandNotificationListener.instance?.diagnose()
        if (diag != null) sb.append("\n").append(diag.take(6000))
        return sb.toString()
    }

    private fun emailDeveloper(subject: String, body: String) {
        val i = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:"))
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .putExtra(Intent.EXTRA_TEXT, body)
        try {
            startActivity(i)
        } catch (e: Exception) {
            copy(SUPPORT_EMAIL)
            Toast.makeText(this, "No email app found — address copied", Toast.LENGTH_LONG).show()
        }
    }

    private fun crashBanner(trace: String): View {
        val c = card("Pulse crashed last time", "Send the error report so it can be fixed.")
        (c as? GlassCard)?.tint = 0xB33A0A10.toInt()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Email report", filled = true) { emailDeveloper("Pulse crash report", trace) }, gap())
        row.addView(pill("Dismiss", filled = false) {
            CrashGuard.clear(this)
            c.visibility = View.GONE
        }, gap())
        c.addView(row)
        return c
    }

    /** "Watch what's new": the release video, linked remotely from update.json. */
    private fun videoCard(): View? {
        // Built into this version; update.json can point a later version at its own video.
        val url = Updates.video(this)?.takeIf { it != WHATS_NEW_VIDEO && !it.isNullOrBlank() && Updates.videoIsNewer(this) } ?: WHATS_NEW_VIDEO
        val c = card(null, null)
        val r = row(IconTile(this, G.PLAY, Ui.C_RED, 40f), "Watch what's new in Pulse 5.5",
            "See everything this update brings in a short video.", null)
        r.setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }
        Motion.pressable(r)
        c.addView(r)
        return c
    }

    private fun hero(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("Pulse", 36f, Color.WHITE, weight = 700).apply { letterSpacing = -0.02f })
        col.addView(text("Dynamic Island for Android", 14f, white70))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))

        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(14f), dp(8f))
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(0x1AFFFFFF); setStroke(dp(1f), 0x29FFFFFF) }
        }
        val dot = View(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(amber) } }
        chip.addView(dot, LinearLayout.LayoutParams(dp(9f), dp(9f)).apply { rightMargin = dp(8f) })
        val st = text("Setup", 13f, Color.WHITE, weight = 600)
        chip.addView(st)
        row.addView(chip)
        statusDot = dot
        statusText = st
        Motion.pulse(dot)
        Motion.enter(row, cardIndex++)
        return row
    }

    private fun renderStatus() {
        val live = Permissions.accessibilityEnabled(this)
        (statusDot?.background as? GradientDrawable)?.setColor(if (live) green else amber)
        statusText?.text = if (live) "Island live" else "Finish setup"
        renderStatusCard()
    }

    private fun mirrorCard(): View {
        val c = card(null, null)
        val phone = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF4B2C8F.toInt(), 0xFF173E73.toInt(), 0xFF0B1220.toInt()),
            ).apply { cornerRadius = dp(24f).toFloat() }
            clipToOutline = true
        }
        val status = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), 0, dp(22f), 0)
            addView(text(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), 14f, Color.WHITE, weight = 600))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(text("5G  87%", 13f, Color.WHITE, weight = 500))
        }
        phone.addView(status, FrameLayout.LayoutParams(-1, dp(40f)))
        try {
            val island = IslandView(this, preview, previewMode = true)
            island.setOnTouchListener { _, _ ->
                showcase?.pauseFor(9_000L)
                updateAutoChip()
                false
            }
            phone.addView(island, FrameLayout.LayoutParams(-1, -1))
        } catch (t: Throwable) {
            Log.e("AuraGlass", "Mirror", t)
            phone.addView(text("Mirror unavailable: ${t.javaClass.simpleName}", 13f, Color.WHITE).apply { setPadding(dp(20f), dp(60f), dp(20f), 0) })
        }
        c.addView(phone, LinearLayout.LayoutParams(-1, dp(300f)))

        caption = text("Music lives around your camera", 15f, Color.WHITE, weight = 600).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(14f), dp(8f), dp(4f))
        }
        c.addView(caption)
        c.addView(text("Touch the island: tap · pull down · swipe · long-press", 12.5f, white45).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10f))
        })

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        autoChip = pill("▶ Auto showcase", filled = false) {
            val sc = showcase ?: return@pill
            showcaseWanted = !sc.running
            if (sc.running) sc.stop() else {
                scenario = null
                scenarioChips.forEach { (_, v) -> stylePill(v, false) }
                sc.start()
            }
            updateAutoChip()
        }
        chips.addView(autoChip, gap())
        DemoScenario.entries.forEach { s ->
            val chip = pill(s.label, filled = false) {
                showcase?.stop()
                updateAutoChip()
                scenario = s
                DemoScenarios.load(this, preview, s)
                scenarioChips.forEach { (k, v) -> stylePill(v, k == s) }
            }
            scenarioChips[s] = chip
            chips.addView(chip, gap())
        }
        c.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(chips)
        })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12f), 0, 0)
        }
        actions.addView(pill("Show on my phone", filled = true) {
            DemoScenarios.load(this, LiveIsland.orchestrator, scenario ?: DemoScenario.SPLIT)
            val msg = if (Permissions.accessibilityEnabled(this)) "Look at the top of your screen" else "Finish setup first — the island isn't running yet"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8f) })
        actions.addView(pill("Clear", filled = false) {
            LiveIsland.orchestrator.removeWhere { it.id.startsWith(DemoScenarios.PREFIX) }
        })
        c.addView(actions)
        val tests = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8f), 0, 0)
        }
        tests.addView(pill("Test unlock animation", filled = false) {
            val oc = com.day.auraglass.overlay.OverlayController.current
            if (oc == null) Toast.makeText(this, "Finish setup first — the island isn't running yet", Toast.LENGTH_SHORT).show()
            else { oc.testUnlock(); Toast.makeText(this, "Watch the top of your screen", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(tests)
        c.addView(pill("▶ Test download bar", filled = false) {
            val oc = com.day.auraglass.overlay.OverlayController.current
            if (oc == null) Toast.makeText(this, "Finish setup first", Toast.LENGTH_SHORT).show() else oc.testDownload()
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        c.addView(pill("▶ Play all event animations", filled = false) {
            val oc = com.day.auraglass.overlay.OverlayController.current
            if (oc == null) Toast.makeText(this, "Finish setup first", Toast.LENGTH_SHORT).show()
            else { oc.testEvents(); Toast.makeText(this, "Watch the island — 14 animations, ~56 s", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8f) })
        return c
    }

    private fun updateAutoChip() {
        val chip = autoChip ?: return
        val on = showcase?.running == true
        chip.text = if (on) "❚❚ Auto showcase" else "▶ Auto showcase"
        stylePill(chip, on)
    }

    private fun setCaption(s: String) {
        val tv = caption ?: return
        tv.animate().alpha(0f).translationY(-dp(6f).toFloat()).setDuration(140L).withEndAction {
            tv.text = s
            tv.translationY = dp(8f).toFloat()
            tv.animate().alpha(1f).translationY(0f).setDuration(600L).setInterpolator(Motion.spring).start()
        }.start()
    }

    private fun setupCard(): View {
        val c = card("Setup", "Pulse does nothing until you allow it.")
        setupTitle = c.getChildAt(0) as? TextView
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setupBox = box
        c.addView(box)
        val engine = text("", 12.5f, white70, weight = 500).apply {
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = GradientDrawable().apply { setColor(0x33000000); cornerRadius = dp(14f).toFloat() }
        }
        c.addView(engine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10f) })
        subscriptions += IslandStatus.text.observe { engine.text = "⚙  $it" }
        return c
    }

    private fun renderSetup() {
        val box = setupBox ?: return
        val a11y = Permissions.accessibilityEnabled(this)
        val notif = Permissions.notificationAccess(this)
        val battery = Permissions.batteryUnrestricted(this)
        val done = listOf(a11y, notif, battery).count { it }
        setupTitle?.text = if (done == 3) "Setup · all done ✓" else "Setup · $done of 3 done"
        box.removeAllViews()
        if (done == 3 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            box.addView(text("Everything is on. Your island is live.", 13.5f, white70))
            return
        }
        box.addView(step(1, "Allow restricted settings", "Installed the APK yourself? App info → ⋮ (top right) → Allow restricted settings. Without it, step 2 stays greyed out.", a11y, "App info") { Permissions.openAppInfo(this) })
        box.addView(step(2, "Turn on the island", "Accessibility → Installed apps → Pulse Island. Draws around your camera; it never reads your screen.", a11y, "Open") { Permissions.openAccessibility(this) })
        box.addView(step(3, "Notification access", "Feeds music, calls, workouts, timers, rides, flights, scores and Maps.", notif, "Open") { Permissions.openNotificationAccess(this) })
        box.addView(step(4, "Unrestricted battery", "Stops your phone from sleeping Pulse. Idle, it draws nothing at all.", battery, "Allow") { Permissions.openBattery(this) })
        val bt = checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        box.addView(step(5, "Bluetooth (optional)", "Shows your Galaxy Buds or watch connecting, with battery.", bt, "Allow") {
            requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 7)
        })
    }

    private fun step(n: Int, title: String, body: String, done: Boolean, action: String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9f), 0, dp(9f))
        }
        val badge = if (done) IconTile(this, G.CHECK, Ui.C_GREEN, 32f) else text("$n", 14f, Color.WHITE, weight = 700).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF); setStroke(dp(1f), 0x33FFFFFF) }
            layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f))
        }
        row.addView(badge, LinearLayout.LayoutParams(if (done) -2 else dp(32f), if (done) -2 else dp(32f)).apply { rightMargin = dp(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15f, Color.WHITE, weight = 600))
        col.addView(text(body, 12.5f, white70))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (!done) row.addView(pill(action, filled = true, onClick = onClick), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10f) })
        return row
    }

    private fun customizeCard(): View {
        val c = card(null, null)
        val cfg = AuraSettings.config.value

        c.addView(toggle("Always-on island", "A permanent black pill around the camera, like iPhone. Tap it for quick controls (flashlight, sound, screenshot, lock), hold it to open Studio.", cfg.alwaysOn) { on ->
            AuraSettings.update { it.copy(alwaysOn = on) }
        })
        c.addView(toggle("Colour", "On = soft iPhone-style colour for each activity. Off = clean white only.", cfg.colorful) { on ->
            AuraSettings.update { it.copy(colorful = on) }
        })
        c.addView(toggle("Auto-expand for events", "Off = notifications, charging and scores stay small until you tap (calls always open)", cfg.autoExpand) { on ->
            AuraSettings.update { it.copy(autoExpand = on) }
        })
        c.addView(toggle("Breathing glow when idle", "The idle pill slowly breathes colour (uses very little battery)", cfg.idleBreathing) { on ->
            AuraSettings.update { it.copy(idleBreathing = on) }
        })

        c.addView(text("Idle shape", 13f, white70, weight = 600).apply { setPadding(dp(2f), dp(10f), 0, dp(8f)) })
        c.addView(Segmented(this, listOf("PILL" to "Pill", "RING" to "Camera ring"), cfg.idleStyle) { key ->
            AuraSettings.update { it.copy(idleStyle = key) }
            showcase?.pauseFor(6_000L)
            preview.removeWhere { it.id.startsWith(DemoScenarios.PREFIX) }
            updateAutoChip()
        }, LinearLayout.LayoutParams(-1, -2))

        return c
    }

    private fun label(s: String) = sectionLabel(s)

    private fun styleTheme(v: TextView, key: String, selected: Boolean) {
        val pair = IslandThemes.colors(key)
        val shape = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            if (pair != null) {
                orientation = GradientDrawable.Orientation.LEFT_RIGHT
                colors = intArrayOf(pair.first, pair.second)
                alpha = if (selected) 255 else 110
            } else {
                setColor(if (selected) accent else 0x1AFFFFFF)
            }
            if (selected) setStroke(dp(2f), Color.WHITE) else setStroke(dp(1f), 0x33FFFFFF)
        }
        v.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
        v.setTextColor(if (pair == null && selected) accentInk else Color.WHITE)
        v.setShadowLayer(if (pair != null) dp(3f).toFloat() else 0f, 0f, 0f, 0x99000000.toInt())
    }


    private fun glassCard(): View {
        val c = card("Liquid Glass", "Pure black like iPhone. The glass appears in motion: a light-catching edge that flares as it moves, then disappears.")
        val cfg = AuraSettings.config.value
        c.addView(slider("Glass flash while moving", cfg.rim, 0f, 1f) { v -> AuraSettings.update { it.copy(rim = v) } })
        c.addView(slider("Inner colour glow (0 = pure black)", cfg.glow, 0f, 1f) { v -> AuraSettings.update { it.copy(glow = v) } })
        c.addView(slider("Chromatic dispersion", cfg.dispersion, 0f, 1f) { v -> AuraSettings.update { it.copy(dispersion = v) } })
        c.addView(slider("Spring bounciness", cfg.bounciness, 0f, 1f) { v -> AuraSettings.update { it.copy(bounciness = v) } })
        return c
    }

    private fun behaviourCard(): View {
        val c = card("Behaviour", null)
        val cfg = AuraSettings.config.value
        c.addView(toggle("Haptics", "Ticks, clicks and thuds tuned for Galaxy's motor", cfg.haptics) { on -> AuraSettings.update { it.copy(haptics = on) } })
        c.addView(toggle("Fade in full-screen", "Docks away during landscape games and video", cfg.hideInFullscreen) { on -> AuraSettings.update { it.copy(hideInFullscreen = on) } })
        c.addView(toggle("Avoid status icons", "Keeps the compact pill clear of the clock and battery", cfg.avoidStatusIcons) { on -> AuraSettings.update { it.copy(avoidStatusIcons = on) } })
        c.addView(toggle("Show on lock screen", null, cfg.showOnLockscreen) { on -> AuraSettings.update { it.copy(showOnLockscreen = on) } })
        c.addView(toggle("Lock icon", "Small padlock in the island on the lock screen", cfg.lockIcon) { on -> AuraSettings.update { it.copy(lockIcon = on) } })
        c.addView(toggle("Unlock animation", "The padlock pops open inside the island when you unlock", cfg.unlockAnimation) { on -> AuraSettings.update { it.copy(unlockAnimation = on) } })
        c.addView(toggle("Beat-synced waveform", "Music bars follow the real bass, mids and vocals (listens to what's playing, never the microphone).\n" + com.day.auraglass.overlay.BeatMeter.status(this), cfg.beatWaveform) { on ->
            AuraSettings.update { it.copy(beatWaveform = on) }
            if (on && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 77)
            }
        })
        c.addView(toggle("Tap outside to close", "Touching anywhere else shrinks the island back", cfg.tapOutsideCloses) { on -> AuraSettings.update { it.copy(tapOutsideCloses = on) } })
        c.addView(toggle("Bluetooth pop-ups", "Only for Buds, headphones and car audio — once per connection", cfg.bluetoothPopups) { on -> AuraSettings.update { it.copy(bluetoothPopups = on) } })
        c.addView(toggle("Keep charging pill", "Stay visible the whole time you're plugged in", cfg.keepChargingPill) { on -> AuraSettings.update { it.copy(keepChargingPill = on) } })
        return c
    }

    private fun priorityCard(): View {
        val c = card("Priority", "Higher wins the main pill. Urgent moments jump the queue on their own.")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        priorityBox = box
        lastPriorityKey = ""
        c.addView(box)
        c.addView(pill("Reset order", filled = false) {
            AuraSettings.update { it.copy(ranks = AuraConfig.defaultRanks()) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8f) })
        renderPriority(AuraSettings.config.value)
        return c
    }

    private fun renderPriority(cfg: AuraConfig) {
        val box = priorityBox ?: return
        val ordered = ActivityKind.entries.sortedByDescending { cfg.ranks[it] ?: it.defaultRank }
        val key = ordered.joinToString { it.name } + cfg.disabledKinds.joinToString { it.name }
        if (key == lastPriorityKey) return
        lastPriorityKey = key
        box.removeAllViews()
        ordered.forEachIndexed { i, kind ->
            val enabled = kind !in cfg.disabledKinds
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(44f)
            }
            row.minimumHeight = dp(54f)
            row.addView(text("${i + 1}", 12f, white45, weight = 600).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(20f), -2))
            val (g, col) = kindIcon(kind)
            row.addView(IconTile(this, g, col, 32f).apply { alpha = if (enabled) 1f else 0.45f }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8f) })
            row.addView(text(kind.label, 14f, if (enabled) Color.WHITE else white45, weight = 500), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(arrow("↑", i > 0) { swapRanks(kind, ordered.getOrNull(i - 1)) })
            row.addView(arrow("↓", i < ordered.lastIndex) { swapRanks(kind, ordered.getOrNull(i + 1)) })
            row.addView(PulseSwitch(this, enabled) { on ->
                AuraSettings.update { c -> c.copy(disabledKinds = if (on) c.disabledKinds - kind else c.disabledKinds + kind) }
            })
            box.addView(row)
        }
    }

    private fun swapRanks(a: ActivityKind, b: ActivityKind?) {
        if (b == null) return
        AuraSettings.update { c ->
            val ra = c.ranks[a] ?: a.defaultRank
            val rb = c.ranks[b] ?: b.defaultRank
            c.copy(ranks = c.ranks + mapOf(a to rb, b to ra))
        }
    }




    /** Each activity's look: pick one option per row. Applies live. */
    private val STYLE_OPTIONS = listOf(
        Triple("lock", "Lock & unlock", listOf("face" to "Face scan", "padlock" to "Padlock", "minimal" to "Minimal")),
        Triple("charging", "Charging", listOf("bolt" to "Glowing bolt", "battery" to "Battery", "ring" to "Ring")),
        Triple("media", "Music", listOf("wave" to "Waveform", "time" to "Time left", "art" to "Album only")),
        Triple("timer", "Timers", listOf("ring" to "Ring", "plain" to "Plain")),
        Triple("recording", "Recording", listOf("pulse" to "Pulsing dot", "solid" to "Solid dot")),
        Triple("workout", "Workouts", listOf("both" to "Time + heart", "heart" to "Heart rate", "time" to "Time only")),
        Triple("holiday", "Holiday themes", listOf("on" to "On", "off" to "Off")),
        Triple("oled", "Screen protection (OLED)", listOf("standard" to "Standard", "max" to "Maximum", "off" to "Off")),
    )

    private fun watchCard(): View {
        val c = card("Galaxy Watch workouts", "After a watch workout syncs, the island shows its summary: time, distance and average heart rate. Turn on Samsung Health → Settings → Health Connect first.")
        val granted = com.day.auraglass.core.liveactivities.HealthWorkouts.granted(this)
        c.addView(pill(if (granted) "Connected ✓" else "Connect Health Connect", filled = !granted) {
            runCatching { requestPermissions(com.day.auraglass.core.liveactivities.HealthWorkouts.PERMISSIONS, 77) }
                .onFailure { Toast.makeText(this, "Health Connect isn't available", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10f) })
        return c
    }

    private fun stylesCard(): View {
        val c = card("Customise activities", "Choose how each activity looks in the island.")
        val cfg = AuraSettings.config.value
        val holidayVisible = com.day.auraglass.overlay.Season.current() != com.day.auraglass.overlay.Season.Theme.NONE ||
            cfg.styles["holiday"] == "off" || run {
                val cal = java.util.Calendar.getInstance()
                (cal.get(java.util.Calendar.MONTH) == java.util.Calendar.DECEMBER && cal.get(java.util.Calendar.DAY_OF_MONTH) >= 20) ||
                    cal.get(java.util.Calendar.MONTH) == java.util.Calendar.JANUARY && cal.get(java.util.Calendar.DAY_OF_MONTH) <= 2
            }
        val icons = mapOf(
            "lock" to (G.LOCK to Ui.C_SILVER), "charging" to (G.BOLT to Ui.C_GREEN), "media" to (G.MUSIC to Ui.C_PINK),
            "timer" to (G.TIMER to Ui.C_ORANGE), "recording" to (G.MIC to Ui.C_RED), "workout" to (G.RUN to Ui.C_GREEN),
            "holiday" to (G.SPARK to Ui.C_YELLOW), "oled" to (G.MOON to Ui.C_INDIGO),
        )
        for ((key, label, options) in STYLE_OPTIONS) {
            if (key == "holiday" && !holidayVisible) continue
            val (g, col) = icons[key] ?: (G.SPARK to Ui.C_SILVER)
            c.addView(row(IconTile(this, g, col), label, null, null).apply { minimumHeight = dp(48f); setPadding(0, dp(10f), 0, dp(6f)) })
            val current = cfg.styles[key] ?: options.first().first
            c.addView(Segmented(this, options, current) { value ->
                AuraSettings.update { it.copy(styles = it.styles + (key to value)) }
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6f) })
        }
        return c
    }

    private fun restylePill(v: TextView, filled: Boolean) = stylePill(v, filled)

    private fun appsCard(): View {
        val c = card("Per-app rules", "Hide the island inside specific apps — camera, games, video players.")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        appsBox = box
        val toggleBtn = pill("Choose apps (${AuraSettings.config.value.hiddenApps.size} hidden)", filled = false) {
            val show = box.visibility != View.VISIBLE
            box.visibility = if (show) View.VISIBLE else View.GONE
            appsToggle?.text = if (show) "Hide app list" else "Choose apps (${AuraSettings.config.value.hiddenApps.size} hidden)"
            if (show && !appsLoaded) loadApps()
        }
        appsToggle = toggleBtn
        c.addView(toggleBtn, LinearLayout.LayoutParams(-2, -2))
        c.addView(box)
        return c
    }

    private fun loadApps() {
        val box = appsBox ?: return
        appsLoaded = true
        box.addView(text("Loading apps…", 13f, white70))
        Thread {
            val apps = try {
                val pm = packageManager
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.ResolveInfoFlags.of(0L))
                    .map { Triple(it.activityInfo.packageName, it.loadLabel(pm).toString(), runCatching { it.loadIcon(pm) }.getOrNull()) }
                    .distinctBy { it.first }
                    .filter { it.first != packageName }
                    .sortedBy { it.second.lowercase() }
            } catch (t: Throwable) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                box.removeAllViews()
                apps.forEach { (pkg, label, ic) ->
                    val iv = android.widget.ImageView(this).apply { setImageDrawable(ic); layoutParams = LinearLayout.LayoutParams(dp(36f), dp(36f)) }
                    box.addView(toggle(label, null, pkg in AuraSettings.config.value.hiddenApps, icon = iv) { on ->
                        AuraSettings.update { c -> c.copy(hiddenApps = if (on) c.hiddenApps + pkg else c.hiddenApps - pkg) }
                    })
                }
            }
        }.start()
    }


    // ═════════════════════════════════════════════════════════════════
    //  Drill-down pages (pushed over the tabs, with a back button)
    // ═════════════════════════════════════════════════════════════════
    private var rootFrame: FrameLayout? = null
    private var navBar: View? = null
    private val stack = ArrayList<View>()
    private var insetTop = 0
    private var insetBottom = 0

    override fun onBackPressed() {
        if (stack.isNotEmpty()) popPage() else super.onBackPressed()
    }

    private fun pushPage(title: String, sub: String, vararg views: () -> View?) {
        val root = rootFrame ?: return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), insetTop + dp(8f), dp(16f), insetBottom + dp(40f))
            clipChildren = false
        }
        val back = TextView(this).apply {
            text = "‹"
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, dp(2f), dp(3f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x1FFFFFFF); setStroke(dp(1f), 0x29FFFFFF) }
            setOnClickListener { popPage() }
            contentDescription = "Back"
        }
        Motion.pressable(back)
        content.addView(back, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { bottomMargin = dp(10f) })
        content.addView(sectionHeader(title, sub))
        views.forEach { make -> make()?.let { content.addView(it) } }
        val page = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(Ui.BG_BOTTOM)
            addView(content)
        }
        val bg = FrameLayout(this).apply {
            addView(MidnightBackground(this@MainActivity), FrameLayout.LayoutParams(-1, -1))
            addView(page, FrameLayout.LayoutParams(-1, -1))
            isClickable = true
            elevation = dp(16f).toFloat()
        }
        page.setBackgroundColor(Color.TRANSPARENT)
        root.addView(bg, FrameLayout.LayoutParams(-1, -1))
        stack += bg
        bg.translationX = resources.displayMetrics.widthPixels.toFloat()
        bg.animate().translationX(0f).setDuration(520L).setInterpolator(Motion.soft).start()
        (stack.getOrNull(stack.size - 2) ?: pages.getOrNull(currentPage))?.animate()?.translationX(-dp(60f).toFloat())?.alpha(0.6f)?.setDuration(420L)?.start()
        navBar?.animate()?.translationY(dp(120f).toFloat())?.setDuration(300L)?.start()
        bg.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun popPage() {
        val top = stack.removeLastOrNull() ?: return
        top.animate().translationX(resources.displayMetrics.widthPixels.toFloat()).setDuration(320L)
            .withEndAction { rootFrame?.removeView(top) }.start()
        (stack.lastOrNull() ?: pages.getOrNull(currentPage))?.animate()?.translationX(0f)?.alpha(1f)?.setDuration(420L)?.setInterpolator(Motion.soft)?.start()
        if (stack.isEmpty()) {
            navBar?.animate()?.translationY(0f)?.setDuration(420L)?.setInterpolator(Motion.soft)?.start()
            // Put the demo back in the mirrors (an activity page shows just its own sample).
            preview.removeWhere { it.id.startsWith(DemoScenarios.PREFIX) }
            DemoScenarios.load(this, preview, scenario ?: DemoScenario.SPLIT)
        }
    }

    /** A row that opens a page: icon tile, title, description and a chevron. */
    private fun navRow(glyph: G, color: Int, title: String, body: String?, open: () -> Unit): View {
        val chev = text("›", 22f, white45).apply { setPadding(dp(4f), 0, 0, dp(2f)) }
        val r = row(IconTile(this, glyph, color), title, body, chev)
        r.isClickable = true
        r.background = RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), null, GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(14f).toFloat() })
        r.setOnClickListener { open() }
        return r
    }

    private fun divider() = View(this).apply { setBackgroundColor(0x14FFFFFF) }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, 1).apply { leftMargin = dp(52f) }
    }

    // ── Home ───────────────────────────────────────────────────────────
    private var statusTitle: TextView? = null
    private var statusBody: TextView? = null
    private var statusTile: FrameLayout? = null

    private fun statusCard(): View {
        val c = card(null, null)
        val tileBox = FrameLayout(this)
        statusTile = tileBox
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(tileBox, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("ISLAND STATUS", 11f, white45, weight = 700).apply { letterSpacing = 0.12f })
        statusTitle = text("", 19f, Color.WHITE, weight = 700).also { col.addView(it) }
        statusBody = text("", 12.5f, white70).also { col.addView(it) }
        top.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        c.addView(top)
        renderStatusCard()
        return c
    }

    private fun renderStatusCard() {
        val a11y = Permissions.accessibilityEnabled(this)
        val notif = Permissions.notificationAccess(this)
        val bat = Permissions.batteryUnrestricted(this)
        val n = listOf(a11y, notif, bat).count { it }
        statusTile?.let { box ->
            box.removeAllViews()
            box.addView(IconTile(this, if (n == 3) G.SHIELD else G.TUNE, if (n == 3) Ui.C_GREEN else Ui.C_ORANGE, 46f))
        }
        statusTitle?.text = if (n == 3) "Island connected" else "Finish setup"
        statusBody?.text = (if (a11y) "✓ Island  " else "✗ Island  ") + (if (notif) "✓ Notifications  " else "✗ Notifications  ") +
            (if (bat) "✓ Battery" else "✗ Battery") + "   ·   $n of 3"
    }

    private fun statTiles(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2) }
        fun tile(label: String, value: String, glyph: G, color: Int): View {
            val c = card(null, null)
            (c.layoutParams as LinearLayout.LayoutParams).topMargin = 0
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(text(label.uppercase(), 10.5f, white45, weight = 700).apply { letterSpacing = 0.1f }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(IconTile(this, glyph, color, 26f))
            c.addView(head)
            c.addView(text(value, 26f, Color.WHITE, weight = 700).apply { letterSpacing = -0.02f })
            return c
        }
        val cfg = AuraSettings.config.value
        val on = ActivityKind.entries.count { it !in cfg.disabledKinds }
        row.addView(tile("Activities", "$on / ${ActivityKind.entries.size}", G.SPARK, Ui.C_PURPLE), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6f); topMargin = dp(12f) })
        row.addView(tile("Version", versionName().substringBefore('-'), G.DOWNLOAD, Ui.C_BLUE), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6f); topMargin = dp(12f) })
        return row
    }

    private fun shortcutsCard(): View {
        val c = card(null, null)
        c.addView(navRow(G.SPARK, Ui.C_PURPLE, "Customize", "Size, motion, glass and colour") { showPage(1) })
        c.addView(divider())
        c.addView(navRow(G.TUNE, Ui.C_GREEN, "Activities", "Turn activities on and style each one") { showPage(2) })
        c.addView(divider())
        c.addView(navRow(G.BELL, Ui.C_ORANGE, "Settings", "Behaviour, apps and help") { showPage(3) })
        return c
    }

    // ── Customize ──────────────────────────────────────────────────────
    private fun islandNavCard(): View {
        val c = card(null, null)
        c.addView(navRow(G.TUNE, Ui.C_BLUE, "Size, shape & position", "Width, height, roundness and placement") { pushSizePage() })
        c.addView(divider())
        c.addView(navRow(G.SPARK, Ui.C_PURPLE, "Animation physics", "Presets, springs, speed and motion blur") { pushPhysicsPage() })
        c.addView(divider())
        c.addView(navRow(G.SHIELD, Ui.C_CYAN, "Liquid Glass", "Edge light, inner glow and colour split") { pushPage("Liquid Glass", "Pure black like iPhone; the glass shows in motion.", { miniMirror() }, { glassCard() }) })
        c.addView(divider())
        c.addView(navRow(G.PEN, Ui.C_PINK, "Glow theme", "The colour of the island's glow") { pushPage("Glow theme", "Pick the light that glows inside the island.", { miniMirror() }, { themeCard() }) })
        return c
    }

    private fun pushSizePage() {
        pushPage("Island size", "Dimensions, shape and position — watch it change live.", { miniMirror() }, {
            val c = card(null, null)
            val cfg = AuraSettings.config.value
            c.addView(sectionLabel("Size"))
            c.addView(slider("Width", cfg.widthScale, 0.8f, 1.4f) { v -> AuraSettings.update { it.copy(widthScale = v) } })
            c.addView(slider("Height", cfg.pillScale, 0.85f, 1.25f) { v -> AuraSettings.update { it.copy(pillScale = v) } })
            c.addView(sectionLabel("Shape"))
            c.addView(slider("Roundness", cfg.roundness, 0.4f, 1f) { v -> AuraSettings.update { it.copy(roundness = v) } })
            c.addView(sectionLabel("Position (your real island)"))
            val dpFmt: (Float) -> String = { v -> "${if (v > 0) "+" else ""}${v.roundToInt()} dp" }
            c.addView(slider("Horizontal (X)", cfg.offsetX, -20f, 20f, format = dpFmt) { v -> AuraSettings.update { it.copy(offsetX = v) } })
            c.addView(slider("Vertical (Y)", cfg.offsetY, -15f, 15f, format = dpFmt) { v -> AuraSettings.update { it.copy(offsetY = v) } })
            c.addView(pill("Reset size & position", filled = false) {
                val d = AuraConfig()
                AuraSettings.update { it.copy(widthScale = d.widthScale, pillScale = d.pillScale, roundness = d.roundness, offsetX = d.offsetX, offsetY = d.offsetY) }
                popPage()
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14f) })
            c
        })
    }

    private fun pushPhysicsPage() {
        pushPage("Animation physics", "Springs, speed and motion blur.", { miniMirror() }, {
            val c = card(null, null)
            val cfg = AuraSettings.config.value
            c.addView(sectionLabel("Presets"))
            val presets = mapOf("ios" to (0.35f to 1.0f), "default" to (0.5f to 1.0f), "snappy" to (0.2f to 1.35f), "bouncy" to (0.85f to 0.9f))
            val current = presets.entries.firstOrNull { (_, v) -> kotlin.math.abs(v.first - cfg.bounciness) < 0.02f && kotlin.math.abs(v.second - cfg.speed) < 0.02f }?.key ?: ""
            c.addView(Segmented(this, listOf("ios" to "iOS", "default" to "Default", "snappy" to "Snappy", "bouncy" to "Bouncy"), current) { k ->
                val (b, sp) = presets.getValue(k)
                AuraSettings.update { it.copy(bounciness = b, speed = sp) }
                popPage(); pushPhysicsPage()
            })
            c.addView(sectionLabel("Springs"))
            c.addView(slider("Bounciness", cfg.bounciness, 0f, 1f) { v -> AuraSettings.update { it.copy(bounciness = v) } })
            c.addView(slider("Speed", cfg.speed, 0.6f, 1.6f, format = { v -> String.format("%.2f×", v) }) { v -> AuraSettings.update { it.copy(speed = v) } })
            c.addView(sectionLabel("Motion blur"))
            val mb = cfg.styles["mb"]?.toFloatOrNull() ?: 1f
            c.addView(toggle("Motion blur", "Content streaks softly while the island morphs — cinematic feel", mb > 0f, icon = IconTile(this, G.SPARK, Ui.C_CYAN)) { on ->
                AuraSettings.update { it.copy(styles = it.styles + ("mb" to if (on) "1" else "0")) }
            })
            c.addView(slider("Blur intensity", mb.coerceAtLeast(0f), 0f, 2f, format = { v -> String.format("%.2f", v) }) { v ->
                AuraSettings.update { it.copy(styles = it.styles + ("mb" to String.format(java.util.Locale.US, "%.2f", v))) }
            })
            c
        })
    }

    private fun themeCard(): View {
        val c = card(null, null)
        val cfg = AuraSettings.config.value
        val themes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val themeChips = HashMap<String, TextView>()
        IslandThemes.names.forEach { (key, name) ->
            val chip = pill(name, filled = false) {
                AuraSettings.update { it.copy(theme = key) }
                themeChips.forEach { (k, v) -> styleTheme(v, k, k == key) }
            }
            styleTheme(chip, key, cfg.theme == key)
            themeChips[key] = chip
            themes.addView(chip, gap())
        }
        c.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(themes) })
        return c
    }

    // ── Activities ─────────────────────────────────────────────────────
    private var activeLabel: TextView? = null
    private var activeBar: View? = null

    private fun activeCard(): View {
        val c = card(null, null)
        c.addView(text("ACTIVE", 11f, white45, weight = 700).apply { letterSpacing = 0.12f })
        activeLabel = text("", 26f, Color.WHITE, weight = 700).also { c.addView(it) }
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(3f).toFloat(); setColor(0x1FFFFFFF) } }
        val fill = View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BLUE_DEEP, Ui.C_CYAN)).apply { cornerRadius = dp(3f).toFloat() } }
        track.addView(fill, FrameLayout.LayoutParams(0, -1))
        activeBar = fill
        c.addView(track, LinearLayout.LayoutParams(-1, dp(5f)).apply { topMargin = dp(10f) })
        track.post { renderActive() }
        subscriptions += AuraSettings.config.observe { safely { renderActive() } }
        return c
    }

    private fun renderActive() {
        val cfg = AuraSettings.config.value
        val total = ActivityKind.entries.size
        val on = ActivityKind.entries.count { it !in cfg.disabledKinds }
        activeLabel?.text = "$on / $total"
        val bar = activeBar ?: return
        val w = (bar.parent as? View)?.width ?: return
        val lp = bar.layoutParams
        lp.width = (w * on / total.toFloat()).roundToInt()
        bar.layoutParams = lp
    }

    private fun describe(k: ActivityKind): String = when (k) {
        ActivityKind.INCOMING_CALL -> "Caller photo and name, answer or decline"
        ActivityKind.ACTIVE_CALL -> "Call timer, mute and speaker"
        ActivityKind.LOCK -> "Lock and unlock animations"
        ActivityKind.ALARM -> "Ringing alarm with snooze"
        ActivityKind.CAST -> "Smart View, hotspot and Live Translate"
        ActivityKind.POWERSHARE -> "Sharing battery with your watch or buds"
        ActivityKind.PAYMENT -> "Tap-to-pay confirmations"
        ActivityKind.NOTIFICATION -> "Messages with reply and actions"
        ActivityKind.SYSTEM_EVENT -> "Ringer, Bluetooth, screenshots and heat"
        ActivityKind.FLASHLIGHT -> "Flashlight with brightness"
        ActivityKind.RECORDING -> "Screen and voice recording time"
        ActivityKind.NAVIGATION -> "Turn-by-turn from Google Maps and Waze"
        ActivityKind.RIDESHARE -> "Driver, car and arrival time"
        ActivityKind.FLIGHT -> "Boarding, gate and flight status"
        ActivityKind.TIMER -> "Timers and stopwatch, live"
        ActivityKind.SPORTS -> "Live scores"
        ActivityKind.DELIVERY -> "Food delivery progress"
        ActivityKind.WORKOUT -> "Workouts and watch summaries"
        ActivityKind.APPLIANCE -> "Washer, dryer and SmartThings"
        ActivityKind.DOWNLOAD -> "Downloads, installs and uploads"
        ActivityKind.MEDIA -> "Now playing with controls"
        ActivityKind.CHARGING -> "Charging speed, time to full and protection"
        else -> "Live activity"
    }

    private fun activitiesListCard(): View {
        val c = card(null, null)
        val cfg = AuraSettings.config.value
        val ordered = ActivityKind.entries.sortedByDescending { cfg.ranks[it] ?: it.defaultRank }
        ordered.forEachIndexed { i, kind ->
            if (i > 0) c.addView(divider())
            val (g, col) = kindIcon(kind)
            val sw = PulseSwitch(this, kind !in cfg.disabledKinds) { on ->
                AuraSettings.update { cc -> cc.copy(disabledKinds = if (on) cc.disabledKinds - kind else cc.disabledKinds + kind) }
            }
            val trail = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            trail.addView(sw)
            trail.addView(text("›", 22f, white45).apply { setPadding(dp(8f), 0, 0, dp(2f)) })
            val r = row(IconTile(this, g, col), kind.label, describe(kind), trail)
            r.isClickable = true
            r.setOnClickListener { pushKindPage(kind) }
            c.addView(r)
        }
        c.addView(pill("Full priority order", filled = false) {
            pushPage("Priority", "Higher wins the main pill. Urgent moments jump the queue.", { priorityCard() })
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        return c
    }

    /** Which "Customise activities" look belongs to which activity. */
    private fun styleKeyFor(k: ActivityKind): String? = when (k) {
        ActivityKind.LOCK -> "lock"
        ActivityKind.CHARGING -> "charging"
        ActivityKind.MEDIA -> "media"
        ActivityKind.TIMER -> "timer"
        ActivityKind.RECORDING -> "recording"
        ActivityKind.WORKOUT -> "workout"
        else -> null
    }

    private fun sampleFor(k: ActivityKind): com.day.auraglass.core.orchestrator.LiveActivity {
        val o = preview
        return when (k) {
            ActivityKind.MEDIA -> DemoScenarios.media(this, o)
            ActivityKind.RIDESHARE -> DemoScenarios.ride()
            ActivityKind.DELIVERY -> DemoScenarios.delivery()
            ActivityKind.SPORTS -> DemoScenarios.sports()
            ActivityKind.TIMER -> DemoScenarios.timer(o, 5 * 60_000L)
            ActivityKind.CHARGING -> DemoScenarios.charging()
            ActivityKind.APPLIANCE -> DemoScenarios.washer()
            ActivityKind.INCOMING_CALL -> DemoScenarios.call(o, true)
            ActivityKind.ACTIVE_CALL -> DemoScenarios.call(o, false)
            ActivityKind.NAVIGATION -> DemoScenarios.nav()
            ActivityKind.WORKOUT -> DemoScenarios.workout()
            ActivityKind.FLIGHT -> DemoScenarios.flight()
            else -> {
                val (g, _) = kindIcon(k)
                com.day.auraglass.core.orchestrator.LiveActivity(
                    id = DemoScenarios.PREFIX + "kind-" + k.name, kind = k, glyph = g, title = k.label,
                    subtitle = describe(k), compactTrailing = when (k) {
                        ActivityKind.RECORDING -> "00:42"; ActivityKind.DOWNLOAD -> "64%"; ActivityKind.FLASHLIGHT -> "On"
                        ActivityKind.ALARM -> "07:00"; ActivityKind.NOTIFICATION -> "New"; else -> ""
                    },
                    progress = if (k == ActivityKind.DOWNLOAD) 0.64f else null,
                )
            }
        }
    }

    private fun pushKindPage(kind: ActivityKind) {
        val cfg = AuraSettings.config.value
        // The live preview shows this activity.
        showcase?.stop(); updateAutoChip()
        preview.removeWhere { true }
        val sample = runCatching { sampleFor(kind) }.getOrNull()
        sample?.let { preview.upsert(it) }
        pushPage(kind.label, describe(kind), {
            val c = card(null, null)
            c.addView(sectionLabel("Live preview"))
            val phone = FrameLayout(this).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF26346B.toInt(), 0xFF101A3A.toInt(), 0xFF070B18.toInt())).apply { cornerRadius = dp(22f).toFloat() }
                clipToOutline = true
            }
            runCatching { phone.addView(IslandView(this, preview, previewMode = true), FrameLayout.LayoutParams(-1, -1)) }
            c.addView(phone, LinearLayout.LayoutParams(-1, dp(220f)))
            c.addView(Segmented(this, listOf("compact" to "Compact", "expanded" to "Expanded"), "compact") { m ->
                if (m == "expanded") sample?.let { preview.expand(it.id) } else preview.collapse()
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
            c
        }, {
            val c = card(null, null)
            c.addView(sectionLabel("General"))
            c.addView(toggle("Enable activity", "Allow it to appear in the island", kind !in cfg.disabledKinds, icon = kindIcon(kind).let { (g, col) -> IconTile(this, g, col) }) { on ->
                AuraSettings.update { cc -> cc.copy(disabledKinds = if (on) cc.disabledKinds - kind else cc.disabledKinds + kind) }
            })
            val w = cfg.styles["w.${kind.name}"]?.toFloatOrNull() ?: 1f
            c.addView(slider("Compact width", w, 0.8f, 1.3f, format = { v -> "${(v * 100).roundToInt()}%" }) { v ->
                AuraSettings.update { it.copy(styles = it.styles + ("w.${kind.name}" to String.format(java.util.Locale.US, "%.2f", v))) }
            })
            styleKeyFor(kind)?.let { key ->
                STYLE_OPTIONS.firstOrNull { it.first == key }?.let { (_, _, options) ->
                    c.addView(sectionLabel("Style"))
                    c.addView(Segmented(this, options, cfg.styles[key] ?: options.first().first) { value ->
                        AuraSettings.update { it.copy(styles = it.styles + (key to value)) }
                    })
                }
            }
            c.addView(sectionLabel("Colour"))
            c.addView(colourRow(kind))
            c.addView(sectionLabel("Behaviour & priority"))
            val ae = cfg.styles["ae.${kind.name}"]?.let { it == "on" } ?: cfg.autoExpand
            c.addView(toggle("Auto expand", "Open big for a moment when it starts", ae, icon = IconTile(this, G.PLUS, Ui.C_ORANGE)) { on ->
                AuraSettings.update { it.copy(styles = it.styles + ("ae.${kind.name}" to if (on) "on" else "off")) }
            })
            val base = kind.defaultRank
            val levels = listOf("low" to "Low", "default" to "Default", "high" to "High", "top" to "Highest")
            val cur = cfg.ranks[kind] ?: base
            val level = when {
                cur <= base - 20 -> "low"; cur >= 98 -> "top"; cur > base -> "high"; else -> "default"
            }
            c.addView(text("Priority level", 13f, white70, weight = 600).apply { setPadding(dp(2f), dp(12f), 0, dp(8f)) })
            c.addView(Segmented(this, levels, level) { l ->
                val r = when (l) { "low" -> (base - 30).coerceAtLeast(1); "high" -> (base + 15).coerceAtMost(97); "top" -> 98; else -> base }
                AuraSettings.update { it.copy(ranks = it.ranks + (kind to r)) }
            })
            c
        })
    }

    private fun colourRow(kind: ActivityKind): View {
        val key = "c.${kind.name}"
        val current = AuraSettings.config.value.styles[key]
        val colours = listOf<String?>(null, "#FFFFFF", "#5AC8FF", "#3D7BFF", "#7C7CFF", "#B57BFF", "#FF5C8A", "#FF5A52", "#FFA23A", "#FFD64A", "#3FD878", "#5FE0CF")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dots = ArrayList<View>()
        fun styleDot(v: View, hex: String?, sel: Boolean) {
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (hex == null) {
                    colors = intArrayOf(0xFF5AC8FF.toInt(), 0xFFB57BFF.toInt(), 0xFFFF5C8A.toInt()); gradientType = GradientDrawable.SWEEP_GRADIENT
                } else setColor(Color.parseColor(hex))
                setStroke(if (sel) dp(3f) else dp(1f), if (sel) Color.WHITE else 0x33FFFFFF)
            }
            v.scaleX = if (sel) 1.12f else 1f; v.scaleY = v.scaleX
        }
        colours.forEach { hex ->
            val v = View(this)
            styleDot(v, hex, hex == current)
            v.setOnClickListener {
                AuraSettings.update { it.copy(styles = if (hex == null) it.styles - key else it.styles + (key to hex)) }
                colours.forEachIndexed { i, h -> styleDot(dots[i], h, h == hex) }
                v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            dots += v
            row.addView(v, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { rightMargin = dp(10f) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(4f), 0, dp(4f))
            clipToPadding = false
            addView(row)
        }
    }

    // ── Settings ───────────────────────────────────────────────────────
    private fun qualityCard(): View {
        val c = card(null, null)
        val cfg = AuraSettings.config.value
        val profiles = mapOf(
            "performance" to Triple(0f, 0f, 0f),
            "balanced" to Triple(AuraConfig().rim, AuraConfig().glow, AuraConfig().dispersion),
            "quality" to Triple(1f, 0.7f, 0.6f),
        )
        val current = profiles.entries.firstOrNull { (_, t) ->
            kotlin.math.abs(t.first - cfg.rim) < 0.02f && kotlin.math.abs(t.second - cfg.glow) < 0.02f && kotlin.math.abs(t.third - cfg.dispersion) < 0.02f
        }?.key ?: ""
        c.addView(row(IconTile(this, G.BOLT, Ui.C_GREEN), "Quality profile",
            "Performance: flat and lightest on battery. Balanced: the signature look. Quality: brighter glass and colour split.", null))
        c.addView(Segmented(this, listOf("performance" to "Performance", "balanced" to "Balanced", "quality" to "Quality"), current) { k ->
            val (r, g, d) = profiles.getValue(k)
            AuraSettings.update { it.copy(rim = r, glow = g, dispersion = d, idleBreathing = if (k == "performance") false else it.idleBreathing) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        return c
    }

    /** Screen protection (OLED) and, in season, the holiday themes switch. */
    private fun screenCard(): View {
        val c = card(null, null)
        val cfg = AuraSettings.config.value
        c.addView(row(IconTile(this, G.MOON, Ui.C_INDIGO), "Screen protection (OLED)",
            "Moves the island by a pixel or two and dims what doesn't change, so nothing burns in.", null))
        val oled = STYLE_OPTIONS.first { it.first == "oled" }.third
        c.addView(Segmented(this, oled, cfg.styles["oled"] ?: "standard") { v ->
            AuraSettings.update { it.copy(styles = it.styles + ("oled" to v)) }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f) })
        val cal = java.util.Calendar.getInstance()
        val m = cal.get(java.util.Calendar.MONTH); val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val season = (m == java.util.Calendar.DECEMBER && d >= 20) || (m == java.util.Calendar.JANUARY && d <= 2) ||
            com.day.auraglass.overlay.Season.current() != com.day.auraglass.overlay.Season.Theme.NONE
        if (season) {
            c.addView(divider())
            c.addView(toggle("Holiday themes", "Festive looks for the island over the holidays", cfg.styles["holiday"] != "off",
                icon = IconTile(this, G.SPARK, Ui.C_YELLOW)) { on ->
                AuraSettings.update { it.copy(styles = it.styles + ("holiday" to if (on) "on" else "off")) }
            })
        }
        return c
    }

    private fun aboutCard(): View {
        val c = card(null, null)
        val v = navRow(G.DOWNLOAD, Ui.C_BLUE, "Version", "Pulse ${versionName()}") {}
        var taps = 0
        v.setOnClickListener { taps++; if (taps >= 5) { taps = 0; showDiagnostics() } }
        c.addView(v)
        c.addView(divider())
        c.addView(navRow(G.SHIELD, Ui.C_GREEN, "Privacy", "Everything happens on your phone. Nothing is collected or sent.") {})
        c.addView(divider())
        c.addView(navRow(G.HEART, Ui.C_PINK, "Made by Rikus Day", "github.com/rikusday-arch/Pulse-") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/rikusday-arch/Pulse-"))) }
        })
        return c
    }

    // ── Glass widgets ──────────────────────────────────────────────────
    private fun glass(fill: Int = 0x8C0B0E18.toInt()) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(28f).toFloat()
        setStroke(dp(1f), 0x29FFFFFF)
    }

    private fun card(title: String?, subtitle: String?): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.card(this@MainActivity)
            setPadding(dp(16f), dp(16f), dp(16f), dp(14f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) }
        }
        if (title != null) c.addView(text(title, 18f, Color.WHITE, weight = 700).apply { letterSpacing = -0.01f })
        if (subtitle != null) c.addView(text(subtitle, 13f, white70).apply { setPadding(0, dp(4f), 0, dp(6f)); setLineSpacing(0f, 1.08f) })
        Motion.enter(c, cardIndex++)
        return c
    }

    /** "| ISLAND": a small blue bar and spaced capitals, like the section labels in iOS Settings. */
    private fun sectionLabel(s: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(18f), 0, dp(8f))
        }
        row.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2f).toFloat(); setColor(Ui.BLUE) }
        }, LinearLayout.LayoutParams(dp(3f), dp(13f)).apply { rightMargin = dp(8f) })
        row.addView(text(s.uppercase(), 11.5f, white45, weight = 700).apply { letterSpacing = 0.12f })
        return row
    }

    /** Icon tile for a setting, picked from its name so every row has its own. */
    private fun iconFor(title: String): Pair<com.day.auraglass.core.graphics.Glyph, Int> {
        val t = title.lowercase()
        return when {
            "always-on" in t -> G.SPARK to Ui.C_BLUE
            "colour" in t || "color" in t -> G.PEN to Ui.C_PINK
            "auto-expand" in t -> G.PLUS to Ui.C_ORANGE
            "breathing" in t -> G.HEART to Ui.C_RED
            "haptic" in t -> G.VIBRATE to Ui.C_PURPLE
            "full-screen" in t -> G.CAST to Ui.C_CYAN
            "status icons" in t -> G.TUNE to Ui.C_MINT
            "lock screen" in t -> G.LOCK to Ui.C_INDIGO
            "lock icon" in t -> G.LOCK to Ui.C_SILVER
            "unlock" in t -> G.SHIELD to Ui.C_GREEN
            "beat" in t || "waveform" in t -> G.MUSIC to Ui.C_PINK
            "tap outside" in t -> G.CLOSE to Ui.C_ORANGE
            "bluetooth" in t -> G.BLUETOOTH to Ui.C_BLUE
            "charging" in t -> G.BOLT to Ui.C_GREEN
            else -> G.SPARK to Ui.C_SILVER
        }
    }

    private fun kindIcon(k: ActivityKind): Pair<com.day.auraglass.core.graphics.Glyph, Int> {
        return when (k) {
            ActivityKind.INCOMING_CALL, ActivityKind.ACTIVE_CALL -> G.PHONE to Ui.C_GREEN
            ActivityKind.LOCK -> G.LOCK to Ui.C_SILVER
            ActivityKind.ALARM -> G.BELL to Ui.C_ORANGE
            ActivityKind.CAST -> G.CAST to Ui.C_BLUE
            ActivityKind.POWERSHARE -> G.BOLT to Ui.C_MINT
            ActivityKind.PAYMENT -> G.CARD to Ui.C_BLUE
            ActivityKind.NOTIFICATION -> G.CHAT to Ui.C_GREEN
            ActivityKind.SYSTEM_EVENT -> G.BELL to Ui.C_PURPLE
            ActivityKind.FLASHLIGHT -> G.FLASHLIGHT to Ui.C_YELLOW
            ActivityKind.RECORDING -> G.MIC to Ui.C_RED
            ActivityKind.NAVIGATION -> G.NAV to Ui.C_BLUE
            ActivityKind.RIDESHARE -> G.CAR to Ui.C_CYAN
            ActivityKind.FLIGHT -> G.PLANE to Ui.C_INDIGO
            ActivityKind.TIMER -> G.TIMER to Ui.C_ORANGE
            ActivityKind.SPORTS -> G.BALL to Ui.C_GREEN
            ActivityKind.DELIVERY -> G.BAG to Ui.C_YELLOW
            ActivityKind.WORKOUT -> G.RUN to Ui.C_GREEN
            ActivityKind.APPLIANCE -> G.WASHER to Ui.C_MINT
            ActivityKind.DOWNLOAD -> G.DOWNLOAD to Ui.C_BLUE
            ActivityKind.MEDIA -> G.MUSIC to Ui.C_PINK
            ActivityKind.CHARGING -> G.BOLT to Ui.C_GREEN
            else -> G.SPARK to Ui.C_SILVER
        }
    }

    /** One settings row: icon tile, title and description, and whatever sits on the right. */
    private fun row(icon: View?, title: String, body: String?, trailing: View?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9f), 0, dp(9f))
            minimumHeight = dp(56f)
        }
        if (icon != null) row.addView(icon, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15f, Color.WHITE, weight = 600))
        if (body != null) col.addView(text(body, 12.5f, white70).apply { setPadding(0, dp(2f), 0, 0); setLineSpacing(0f, 1.06f) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) row.addView(trailing, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10f) })
        return row
    }

    private fun text(s: String, sizeSp: Float, color: Int, weight: Int = 400) = TextView(this).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
    }

    private fun pill(label: String, filled: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14f
        typeface = Typeface.create(Typeface.SANS_SERIF, 600, false)
        gravity = Gravity.CENTER
        setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        stylePill(this, filled)
        Motion.pressable(this)
    }

    private fun stylePill(v: TextView, filled: Boolean) {
        val shape = if (filled) {
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Ui.blend(Ui.BLUE, Color.WHITE, 0.12f), Ui.BLUE_DEEP)).apply {
                cornerRadius = dp(24f).toFloat()
                setStroke(dp(1f), 0x40FFFFFF)
            }
        } else {
            GradientDrawable().apply {
                cornerRadius = dp(24f).toFloat()
                setColor(0x14FFFFFF)
                setStroke(dp(1f), 0x24FFFFFF)
            }
        }
        v.background = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null)
        v.setTextColor(if (filled) accentInk else Color.WHITE)
    }

    private fun arrow(label: String, enabled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(if (enabled) accent else 0x33FFFFFF)
        isEnabled = enabled
        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        if (enabled) setOnClickListener { onClick() }
    }

    private fun gap() = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8f) }

    private fun toggle(title: String, body: String?, checked: Boolean, icon: View? = null, onChange: (Boolean) -> Unit): View {
        val tile = icon ?: iconFor(title).let { (g, c) -> IconTile(this, g, c) }
        val sw = PulseSwitch(this, checked) { on -> onChange(on) }
        val r = row(tile, title, body, sw)
        r.setOnClickListener { sw.set(!sw.isChecked); sw.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); onChange(sw.isChecked) }
        return r
    }

    private fun slider(
        label: String,
        value: Float,
        min: Float,
        max: Float,
        format: ((Float) -> String)? = null,
        onChange: (Float) -> Unit,
    ): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(6f), 0, 0) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pct = text("", 13f, Ui.blend(Ui.BLUE, Color.WHITE, 0.35f), weight = 700)
        fun show(v: Float) { pct.text = format?.invoke(v) ?: "${((v - min) / (max - min) * 100).roundToInt()}%" }
        show(value)
        head.addView(text(label, 14f, Color.WHITE, weight = 500), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(pct)
        col.addView(head)
        col.addView(SeekBar(this).apply {
            this.max = 1000
            progress = (((value - min) / (max - min)) * 1000).roundToInt()
            // Slim glass track, blue fill, a white knob with a soft shadow (like iOS).
            val trackBg = GradientDrawable().apply { cornerRadius = dp(3f).toFloat(); setColor(0x26FFFFFF) }
            val fillD = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Ui.BLUE_DEEP, Ui.blend(Ui.BLUE, Color.WHITE, 0.15f))).apply { cornerRadius = dp(3f).toFloat() }
            progressDrawable = android.graphics.drawable.LayerDrawable(arrayOf(trackBg,
                android.graphics.drawable.ClipDrawable(fillD, Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL))).apply {
                setId(0, android.R.id.background); setId(1, android.R.id.progress)
            }
            minHeight = dp(5f); maxHeight = dp(5f)
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setSize(dp(24f), dp(24f))
                setStroke(dp(1f), 0x22000000)
            }
            splitTrack = false
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = min + (max - min) * p / 1000f
                    show(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {
                    showcase?.pauseFor(6_000L)
                    updateAutoChip()
                }
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        })
        return col
    }
}

private const val SUPPORT_EMAIL = "Rikusday@gmail.com"
/** The Pulse 5.5 "what's new" video. */
private const val WHATS_NEW_VIDEO = "https://youtube.com/shorts/wpSk3yqg5m0"
