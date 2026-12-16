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

    private val white70 = 0xB3FFFFFF.toInt()
    private val white45 = 0x73FFFFFF
    private val green = 0xFF30D158.toInt()
    private val amber = 0xFFFFB340.toInt()
    // Monochrome, Apple-style: white buttons with black text, green switches.
    private val accent = 0xFFFFFFFF.toInt()
    private val accentInk = 0xFF000000.toInt()
    private val switchOn = 0xFF34C759.toInt()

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
        updateSlot.addView(c)
    }

    override fun onPause() {
        if (learnSense != null) { endLearning(); showAddButton() }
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
        val root = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        aurora = AuroraView(this).also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }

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
        pages += page({ crash?.let { crashBanner(it) } }, { updateSlot }, { hero() }, { mirrorCard() }, { setupCard() })
        pages += page({ sectionHeader("Style", "Shape, motion and glass — watch the island change live.") }, { miniMirror() }, { customizeCard() }, { glassCard() })
        pages += page({ sectionHeader("Activities", "What lives in your island, and what comes first.") }, { stylesCard() }, { accessoriesCard() }, { watchCard() }, { priorityCard() })
        pages += page({ sectionHeader("Settings", "How Pulse behaves around the rest of One UI.") }, { behaviourCard() }, { appsCard() }, { feedbackCard() }, {
            text("Pulse ${versionName()}", 12f, white45).apply {
                gravity = Gravity.CENTER; setPadding(0, dp(18f), 0, dp(18f))
                var taps = 0
                setOnClickListener {
                    taps++
                    if (taps >= 5) { taps = 0; showDiagnostics() }
                }
            }
        })
        pages.forEachIndexed { i, pg ->
            pg.visibility = if (i == 0) View.VISIBLE else View.GONE
            root.addView(pg, FrameLayout.LayoutParams(-1, -1))
        }

        val nav = buildTabBar()
        root.addView(nav, FrameLayout.LayoutParams(-1, dp(66f), Gravity.BOTTOM).apply {
            setMargins(dp(18f), 0, dp(18f), dp(14f))
        })

        // Android 15 draws edge-to-edge: keep content clear of the status and navigation bars.
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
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
        col.addView(text(title, 34f, Color.WHITE, weight = 700).apply { letterSpacing = -0.02f })
        col.addView(text(sub, 14f, white70))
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

    /** Floating Liquid Glass tab bar: a soft pill springs between tabs. */
    private fun buildTabBar(): View {
        val bar = GlassCard(this).apply {
            orientation = LinearLayout.HORIZONTAL
            radius = dp(33f).toFloat()
            tint = 0x8C05060A.toInt()
            elevation = dp(8f).toFloat()
        }
        val frame = FrameLayout(this)
        val indicator = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(26f).toFloat()
                setColor(0x2EFFFFFF)
                setStroke(dp(1f), 0x26FFFFFF)
            }
        }
        tabIndicator = indicator
        frame.addView(indicator, FrameLayout.LayoutParams(0, -1).apply { setMargins(0, dp(7f), 0, dp(7f)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("Home", "Style", "Activities", "Settings").forEachIndexed { i, name ->
            val t = text(name, 13.5f, if (i == 0) Color.WHITE else white45, weight = if (i == 0) 700 else 500).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { showPage(i) }
            }
            Motion.pressable(t)
            tabLabels += t
            row.addView(t, LinearLayout.LayoutParams(0, -1, 1f))
        }
        frame.addView(row, FrameLayout.LayoutParams(-1, -1))
        bar.addView(frame, LinearLayout.LayoutParams(-1, -1))
        frame.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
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
        tabIndicator?.animate()?.translationX((index * w).toFloat())?.setDuration(620L)?.setInterpolator(Motion.spring)?.start()
        tabIndicator?.animate()?.scaleY(0.86f)?.setDuration(90L)?.withEndAction {
            tabIndicator?.animate()?.scaleY(1f)?.setDuration(500L)?.setInterpolator(Motion.spring)?.start()
        }?.start()
        tabLabels.forEachIndexed { i, t ->
            t.setTextColor(if (i == index) Color.WHITE else white45)
            t.typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, if (i == index) 700 else 500, false)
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

    private fun hero(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("Pulse", 36f, Color.WHITE, weight = 700).apply { letterSpacing = -0.02f })
        col.addView(text("Liquid Glass Dynamic Island", 14f, white70))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))

        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(14f), dp(8f))
            background = glass(0x66000000)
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
        val badge = text(if (done) "✓" else "$n", 14f, Color.WHITE, weight = 700).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (done) green else 0x26FFFFFF) }
        }
        row.addView(badge, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { rightMargin = dp(12f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15f, Color.WHITE, weight = 600))
        col.addView(text(body, 12.5f, white70))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (!done) row.addView(pill(action, filled = true, onClick = onClick), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10f) })
        return row
    }

    private fun customizeCard(): View {
        val c = card("Customize", "Make the island yours. Everything saves instantly and stays saved.")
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

        c.addView(label("Idle shape"))
        val shapes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val shapeChips = HashMap<String, TextView>()
        listOf("PILL" to "Pill", "RING" to "Camera ring").forEach { (key, name) ->
            val chip = pill(name, filled = cfg.idleStyle == key) {
                AuraSettings.update { it.copy(idleStyle = key) }
                shapeChips.forEach { (k, v) -> stylePill(v, k == key) }
                showcase?.pauseFor(6_000L)
                preview.removeWhere { it.id.startsWith(DemoScenarios.PREFIX) }
                updateAutoChip()
            }
            shapeChips[key] = chip
            shapes.addView(chip, gap())
        }
        c.addView(shapes)

        c.addView(label("Glow theme"))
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

        c.addView(label("Shape & motion"))
        c.addView(slider("Island width", cfg.widthScale, 0.8f, 1.4f) { v -> AuraSettings.update { it.copy(widthScale = v) } })
        c.addView(slider("Island height", cfg.pillScale, 0.85f, 1.25f) { v -> AuraSettings.update { it.copy(pillScale = v) } })
        c.addView(slider("Roundness", cfg.roundness, 0.4f, 1f) { v -> AuraSettings.update { it.copy(roundness = v) } })
        c.addView(slider("Animation speed", cfg.speed, 0.6f, 1.6f, format = { v -> String.format("%.1f×", v) }) { v -> AuraSettings.update { it.copy(speed = v) } })

        c.addView(label("Fine-tune position (your real island)"))
        val dpFmt: (Float) -> String = { v -> "${if (v > 0) "+" else ""}${v.roundToInt()} dp" }
        c.addView(slider("Left ↔ right", cfg.offsetX, -20f, 20f, format = dpFmt) { v -> AuraSettings.update { it.copy(offsetX = v) } })
        c.addView(slider("Up ↕ down", cfg.offsetY, -15f, 15f, format = dpFmt) { v -> AuraSettings.update { it.copy(offsetY = v) } })

        c.addView(pill("Reset customization", filled = false) {
            val d = AuraConfig()
            AuraSettings.update {
                it.copy(alwaysOn = d.alwaysOn, idleStyle = d.idleStyle, idleBreathing = d.idleBreathing, theme = d.theme,
                    widthScale = d.widthScale, pillScale = d.pillScale, roundness = d.roundness, speed = d.speed,
                    offsetX = d.offsetX, offsetY = d.offsetY)
            }
            recreate()
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10f) })
        return c
    }

    private fun label(s: String) = text(s.uppercase(), 11.5f, white45, weight = 700).apply {
        letterSpacing = 0.08f
        setPadding(0, dp(14f), 0, dp(8f))
    }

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
            row.addView(text("${i + 1}", 13f, white45), LinearLayout.LayoutParams(dp(26f), -2))
            row.addView(text(kind.label, 14f, if (enabled) Color.WHITE else white45), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(arrow("↑", i > 0) { swapRanks(kind, ordered.getOrNull(i - 1)) })
            row.addView(arrow("↓", i < ordered.lastIndex) { swapRanks(kind, ordered.getOrNull(i + 1)) })
            row.addView(Switch(this).apply {
                isChecked = enabled
                setOnCheckedChangeListener { _, on ->
                    AuraSettings.update { c -> c.copy(disabledKinds = if (on) c.disabledKinds - kind else c.disabledKinds + kind) }
                }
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
        for ((key, label, options) in STYLE_OPTIONS) {
            if (key == "holiday" && !holidayVisible) continue
            c.addView(text(label, 14f, Color.WHITE), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val current = cfg.styles[key] ?: options.first().first
            val pills = ArrayList<TextView>()
            options.forEach { (value, name) ->
                lateinit var p: TextView
                p = pill(name, filled = value == current) {
                    AuraSettings.update { it.copy(styles = it.styles + (key to value)) }
                    // Re-style the row in place.
                    pills.forEachIndexed { i, v -> restylePill(v, options[i].first == value) }
                }
                pills += p
                row.addView(p, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f); topMargin = dp(6f) })
            }
            c.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        }
        return c
    }

    private fun restylePill(v: TextView, filled: Boolean) = stylePill(v, filled)

    // ── Magnetic accessories ───────────────────────────────────────────
    private var accList: LinearLayout? = null
    private var accLearn: LinearLayout? = null
    private var learnSense: com.day.auraglass.core.liveactivities.MagSense? = null
    private val learnHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun accessoriesCard(): View {
        val store = com.day.auraglass.core.liveactivities.AccessoryStore
        store.init(this)
        val c = card(
            "Magnetic accessories",
            "Snap on a wallet, cooler or charger and a glowing ring plays, like MagSafe on iPhone. No tags needed: Pulse learns each accessory's magnetic fingerprint once. Works with a magnetic case or ring.",
        )
        if (com.day.auraglass.core.liveactivities.MagSense(this) { }.available.not()) {
            c.addView(text("This phone has no magnetic sensor, so accessories can't be detected.", 13f, amber))
            return c
        }
        c.addView(toggle("Accessory animations", "Ring in the middle of the screen when an accessory snaps on", store.enabled) { on -> store.setEnabled(on) })
        c.addView(toggle("Ring for other magnets", "A plain white ring for magnetic things Pulse hasn't learned", store.generic) { on -> store.setGeneric(on) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        accList = list
        c.addView(list)
        renderAccessories()
        val learn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        accLearn = learn
        c.addView(learn)
        showAddButton()
        return c
    }

    private fun renderAccessories() {
        val list = accList ?: return
        list.removeAllViews()
        val store = com.day.auraglass.core.liveactivities.AccessoryStore
        if (store.list.isEmpty()) {
            list.addView(text("No accessories yet.", 13f, white45).apply { setPadding(0, dp(6f), 0, dp(2f)) })
            return
        }
        store.list.forEach { a ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8f), 0, dp(8f))
            }
            row.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(a.color) }
            }, LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { marginEnd = dp(12f) })
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(text(a.name, 15f, Color.WHITE, weight = 500))
            col.addView(text("${a.type.label} · ${a.strength.roundToInt()} µT", 12.5f, white70))
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(pill("Test", filled = false) { playRing(a.name, a.color, a.type, true) }, gap())
            row.addView(pill("Remove", filled = false) {
                store.remove(a.id)
                renderAccessories()
            })
            list.addView(row)
        }
    }

    private fun playRing(name: String, color: Int, type: com.day.auraglass.core.liveactivities.AccessoryType, on: Boolean) {
        val svc = com.day.auraglass.overlay.OverlayController.current
        if (svc == null) {
            Toast.makeText(this, "Turn on the island engine first (Home → Setup)", Toast.LENGTH_SHORT).show()
            return
        }
        svc.showAccessoryRing(name, color, type, on, if (type == com.day.auraglass.core.liveactivities.AccessoryType.COOLER) "36°" else "")
    }

    private fun showAddButton() {
        val learn = accLearn ?: return
        learn.removeAllViews()
        learn.addView(pill("Add accessory", filled = true) { learnStep1() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10f) })
    }

    private fun learnStep1() {
        val learn = accLearn ?: return
        learn.removeAllViews()
        learn.addView(text("1 · Take everything off the back of your phone (keep your magnetic case on). Lay the phone flat on a table.", 14f, Color.WHITE).apply { setPadding(0, dp(12f), 0, dp(8f)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Ready", filled = true) { learnStep2() }, gap())
        row.addView(pill("Cancel", filled = false) { endLearning(); showAddButton() })
        learn.addView(row)
    }

    private fun learnStep2() {
        val learn = accLearn ?: return
        learn.removeAllViews()
        val store = com.day.auraglass.core.liveactivities.AccessoryStore
        store.learning = true
        val msg = text("2 · Now snap the accessory onto the back. Keep the phone still on the table.", 14f, Color.WHITE).apply { setPadding(0, dp(12f), 0, dp(4f)) }
        val meter = text("Listening…", 12.5f, white70)
        learn.addView(msg)
        learn.addView(meter)
        learn.addView(pill("Cancel", filled = false) { endLearning(); showAddButton() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8f) })
        learnSense?.stop()
        val sense = com.day.auraglass.core.liveactivities.MagSense(this) { step ->
            if (step.strength >= com.day.auraglass.core.liveactivities.MagSense.THRESHOLD) {
                endLearning()
                learnStep3(step)
            }
        }
        learnSense = sense
        sense.start(fast = true)
        val tick = object : Runnable {
            override fun run() {
                if (learnSense !== sense) return
                meter.text = "Listening… field ${sense.lastStrength.roundToInt()} µT"
                learnHandler.postDelayed(this, 250L)
            }
        }
        learnHandler.post(tick)
    }

    private fun learnStep3(step: com.day.auraglass.core.liveactivities.MagStep) {
        val learn = accLearn ?: return
        learn.removeAllViews()
        val store = com.day.auraglass.core.liveactivities.AccessoryStore
        val buzz = step.jitter > store.FAN_JITTER
        learn.addView(text("Got it ✓  Strength ${step.strength.roundToInt()} µT" + if (buzz) " · fan detected" else "", 15f, green, weight = 600).apply { setPadding(0, dp(12f), 0, dp(2f)) })
        val twin = store.list.firstOrNull { store.distance(it, step.xy, step.dz, step.jitter) < 0.22f }
        if (twin != null) learn.addView(text("This feels a lot like “${twin.name}”, so the two might get mixed up.", 12.5f, amber))

        learn.addView(label("Name"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        val nameBox = EditText(this).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(white45)
            hint = if (buzz) "Cooler" else "Wallet"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            textSize = 16f
        }
        learn.addView(nameBox)

        var type = if (buzz) com.day.auraglass.core.liveactivities.AccessoryType.COOLER else com.day.auraglass.core.liveactivities.AccessoryType.WALLET
        var color = if (buzz) store.COLORS[0] else store.COLORS[1]

        learn.addView(label("Type"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        val types = com.day.auraglass.core.liveactivities.AccessoryType.entries
        val typeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val typePills = ArrayList<TextView>()
        types.forEach { tp ->
            val p = pill(tp.label, filled = tp == type) {
                type = tp
                typePills.forEachIndexed { i, v -> stylePill(v, types[i] == tp) }
            }
            typePills += p
            typeRow.addView(p, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f); topMargin = dp(6f) })
        }
        learn.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(typeRow) })

        learn.addView(label("Ring colour"), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12f) })
        val colorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dots = ArrayList<View>()
        fun styleDot(v: View, col: Int, on: Boolean) {
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(col)
                if (on) setStroke(dp(3f), Color.WHITE)
            }
        }
        store.COLORS.forEach { col ->
            val d = View(this).apply {
                isClickable = true
                setOnClickListener {
                    color = col
                    dots.forEachIndexed { i, v -> styleDot(v, store.COLORS[i], store.COLORS[i] == col) }
                }
            }
            styleDot(d, col, col == color)
            dots += d
            colorRow.addView(d, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(10f); topMargin = dp(8f) })
        }
        learn.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(colorRow) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Save", filled = true) {
            val name = nameBox.text.toString().trim().ifEmpty { type.label }
            val a = com.day.auraglass.core.liveactivities.Accessory(
                id = "acc" + System.currentTimeMillis(), name = name, type = type, color = color,
                xy = step.xy, z = step.dz, jitter = step.jitter,
            )
            store.add(a)
            renderAccessories()
            showAddButton()
            playRing(a.name, a.color, a.type, true)
            Toast.makeText(this, "Saved. Take it off and snap it back on to try it.", Toast.LENGTH_LONG).show()
        }, gap())
        row.addView(pill("Try again", filled = false) { learnStep1() }, gap())
        row.addView(pill("Cancel", filled = false) { showAddButton() })
        learn.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14f) })
    }

    private fun endLearning() {
        learnSense?.stop()
        learnSense = null
        learnHandler.removeCallbacksAndMessages(null)
        // Give the snap a moment to settle before the island service listens again.
        learnHandler.postDelayed({ com.day.auraglass.core.liveactivities.AccessoryStore.learning = false }, 1_500L)
    }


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
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .distinctBy { it.first }
                    .filter { it.first != packageName }
                    .sortedBy { it.second.lowercase() }
            } catch (t: Throwable) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                box.removeAllViews()
                apps.forEach { (pkg, label) ->
                    box.addView(toggle(label, null, pkg in AuraSettings.config.value.hiddenApps) { on ->
                        AuraSettings.update { c -> c.copy(hiddenApps = if (on) c.hiddenApps + pkg else c.hiddenApps - pkg) }
                    })
                }
            }
        }.start()
    }

    // ── Glass widgets ──────────────────────────────────────────────────
    private fun glass(fill: Int = 0x8C0B0E18.toInt()) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(28f).toFloat()
        setStroke(dp(1f), 0x29FFFFFF)
    }

    private fun card(title: String?, subtitle: String?): LinearLayout {
        val c = GlassCard(this).apply {
            orientation = LinearLayout.VERTICAL
            tint = 0xB80E0F12.toInt()     // solid graphite card, like iOS grouped lists
            setPadding(dp(18f), dp(18f), dp(18f), dp(16f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f) }
        }
        if (title != null) c.addView(text(title, 19f, Color.WHITE, weight = 700))
        if (subtitle != null) c.addView(text(subtitle, 13f, white70).apply { setPadding(0, dp(4f), 0, dp(8f)) })
        Motion.enter(c, cardIndex++)
        return c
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
        val shape = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            if (filled) {
                setColor(accent)
            } else {
                setColor(0x1AFFFFFF)
                setStroke(dp(1f), 0x33FFFFFF)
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

    private fun toggle(title: String, body: String?, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, dp(8f))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15f, Color.WHITE, weight = 500))
        if (body != null) col.addView(text(body, 12.5f, white70))
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Switch(this).apply {
            isChecked = checked
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(0xFFFFFFFF.toInt(), 0xFFE5E5EA.toInt()))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(switchOn, 0x40FFFFFF))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
        return row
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
        val pct = text("", 13f, white70, weight = 600)
        fun show(v: Float) { pct.text = format?.invoke(v) ?: "${((v - min) / (max - min) * 100).roundToInt()}%" }
        show(value)
        head.addView(text(label, 14f, Color.WHITE, weight = 500), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(pct)
        col.addView(head)
        col.addView(SeekBar(this).apply {
            this.max = 1000
            progress = (((value - min) / (max - min)) * 1000).roundToInt()
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(0x40FFFFFF)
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
