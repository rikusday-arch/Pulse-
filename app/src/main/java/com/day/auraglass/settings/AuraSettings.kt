package com.day.auraglass.settings

import android.content.Context
import android.content.SharedPreferences
import com.day.auraglass.core.orchestrator.ActivityKind
import com.day.auraglass.core.ValueStream
import java.util.concurrent.CopyOnWriteArrayList

data class AuraConfig(
    val glow: Float = 0f,                    // 0 = pure black body, like iPhone
    val rim: Float = 0.8f,
    val dispersion: Float = 0.6f,
    val bounciness: Float = 0.45f,
    val pillScale: Float = 1f,
    val avoidStatusIcons: Boolean = true,
    val hideInFullscreen: Boolean = true,
    val showOnLockscreen: Boolean = true,
    val lockIcon: Boolean = true,
    val unlockAnimation: Boolean = true,
    val volumeHud: Boolean = true,
    val tapOutsideCloses: Boolean = true,
    val beatWaveform: Boolean = true,
    val haptics: Boolean = true,
    val keepChargingPill: Boolean = true,
    val systemMonitor: Boolean = false,
    // Customization
    val alwaysOn: Boolean = true,
    val autoExpand: Boolean = false,
    val colorful: Boolean = true,            // false = clean monochrome (white/grey), true = app colours
    val bluetoothPopups: Boolean = true,         // events stay compact unless you tap (calls always expand)
    val idleStyle: String = "PILL",          // PILL · RING
    val idleBreathing: Boolean = false,
    val theme: String = "AUTO",              // AUTO · MONET · AURORA · SUNSET · OCEAN · EMERALD · GOLD · MONO
    val widthScale: Float = 1f,
    val roundness: Float = 1f,
    val speed: Float = 1f,
    val offsetX: Float = 0f,                 // dp nudge, real island only
    val offsetY: Float = 0f,
    val ranks: Map<ActivityKind, Int> = defaultRanks(),
    val disabledKinds: Set<ActivityKind> = emptySet(),
    /** Per-activity look, e.g. "lock" → "face", "charging" → "ring". Missing = the default. */
    val styles: Map<String, String> = emptyMap(),
    val hiddenApps: Set<String> = emptySet(),
) {
    companion object {
        fun defaultRanks(): Map<ActivityKind, Int> = ActivityKind.entries.associateWith { it.defaultRank }
    }
}

/** Single source of truth for Studio settings, shared live with the overlay (same process). */
object AuraSettings {
    private var prefs: SharedPreferences? = null
    private val _config = ValueStream(AuraConfig())
    val config: ValueStream<AuraConfig> get() = _config
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("auraglass", Context.MODE_PRIVATE)
        prefs = p
        _config.value = read(p)
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun update(transform: (AuraConfig) -> AuraConfig) {
        val next = transform(_config.value)
        if (next == _config.value) return
        _config.value = next
        prefs?.let { write(it, next) }
        listeners.forEach { it() }
    }

    private const val SCHEMA = 5

    private fun read(p: SharedPreferences): AuraConfig {
        val d = AuraConfig()
        val oldSchema = p.getInt("schema", 1)
        if (oldSchema < 5) {
            // 2.1: the charging animation now stays in the island until unplugged.
            p.edit().putBoolean("keepChargingPill", true).apply()
        }
        if (oldSchema < 4) {
            // Older versions saved defaults that have since changed: reset those once.
            p.edit()
                .putBoolean("showOnLockscreen", true)
                .putBoolean("alwaysOn", true)
                .putFloat("glow", 0f)
                .putBoolean("idleBreathing", false)
                .putBoolean("autoExpand", false)
                .putFloat("roundness", 1f)
                .apply()
        }
        if (oldSchema < SCHEMA) p.edit().putInt("schema", SCHEMA).apply()
        return AuraConfig(
            glow = p.getFloat("glow", d.glow),
            rim = p.getFloat("rim", d.rim),
            dispersion = p.getFloat("dispersion", d.dispersion),
            bounciness = p.getFloat("bounciness", d.bounciness),
            pillScale = p.getFloat("pillScale", d.pillScale),
            avoidStatusIcons = p.getBoolean("avoidStatusIcons", d.avoidStatusIcons),
            hideInFullscreen = p.getBoolean("hideInFullscreen", d.hideInFullscreen),
            showOnLockscreen = p.getBoolean("showOnLockscreen", d.showOnLockscreen),
            lockIcon = p.getBoolean("lockIcon", d.lockIcon),
            unlockAnimation = p.getBoolean("unlockAnimation", d.unlockAnimation),
            volumeHud = p.getBoolean("volumeHud", d.volumeHud),
            tapOutsideCloses = p.getBoolean("tapOutsideCloses", d.tapOutsideCloses),
            beatWaveform = p.getBoolean("beatWaveform", d.beatWaveform),
            haptics = p.getBoolean("haptics", d.haptics),
            keepChargingPill = p.getBoolean("keepChargingPill", d.keepChargingPill),
            systemMonitor = p.getBoolean("systemMonitor", d.systemMonitor),
            alwaysOn = p.getBoolean("alwaysOn", d.alwaysOn),
            autoExpand = p.getBoolean("autoExpand", d.autoExpand),
            colorful = p.getBoolean("colorful2", d.colorful),
            bluetoothPopups = p.getBoolean("bluetoothPopups", d.bluetoothPopups),
            idleStyle = p.getString("idleStyle", d.idleStyle) ?: d.idleStyle,
            idleBreathing = p.getBoolean("idleBreathing", d.idleBreathing),
            theme = p.getString("theme", d.theme) ?: d.theme,
            widthScale = p.getFloat("widthScale", d.widthScale),
            roundness = p.getFloat("roundness", d.roundness),
            speed = p.getFloat("speed", d.speed),
            offsetX = p.getFloat("offsetX", d.offsetX),
            offsetY = p.getFloat("offsetY", d.offsetY),
            // v2: orders saved by older versions kept their old defaults (charging could beat
            // recording), so they start fresh once.
            ranks = if (p.getInt("ranks_v", 0) < 2) AuraConfig.defaultRanks()
                else ActivityKind.entries.associateWith { p.getInt("rank_${it.name}", it.defaultRank) },
            disabledKinds = p.getStringSet("disabledKinds", emptySet()).orEmpty()
                .mapNotNull { name -> ActivityKind.entries.firstOrNull { it.name == name } }.toSet(),
            hiddenApps = p.getStringSet("hiddenApps", emptySet()).orEmpty().toSet(),
            styles = p.getStringSet("styles", emptySet()).orEmpty()
                .mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap(),
        )
    }

    private fun write(p: SharedPreferences, c: AuraConfig) {
        p.edit().apply {
            putFloat("glow", c.glow)
            putFloat("rim", c.rim)
            putFloat("dispersion", c.dispersion)
            putFloat("bounciness", c.bounciness)
            putFloat("pillScale", c.pillScale)
            putBoolean("avoidStatusIcons", c.avoidStatusIcons)
            putBoolean("hideInFullscreen", c.hideInFullscreen)
            putBoolean("showOnLockscreen", c.showOnLockscreen)
            putBoolean("haptics", c.haptics)
            putBoolean("keepChargingPill", c.keepChargingPill)
            putBoolean("systemMonitor", c.systemMonitor)
            putBoolean("alwaysOn", c.alwaysOn)
            putBoolean("autoExpand", c.autoExpand)
            putBoolean("colorful2", c.colorful)
            putBoolean("bluetoothPopups", c.bluetoothPopups)
            putBoolean("lockIcon", c.lockIcon)
            putBoolean("unlockAnimation", c.unlockAnimation)
            putBoolean("volumeHud", c.volumeHud)
            putBoolean("tapOutsideCloses", c.tapOutsideCloses)
            putBoolean("beatWaveform", c.beatWaveform)
            putString("idleStyle", c.idleStyle)
            putBoolean("idleBreathing", c.idleBreathing)
            putString("theme", c.theme)
            putFloat("widthScale", c.widthScale)
            putFloat("roundness", c.roundness)
            putFloat("speed", c.speed)
            putFloat("offsetX", c.offsetX)
            putFloat("offsetY", c.offsetY)
            c.ranks.forEach { (k, v) -> putInt("rank_${k.name}", v) }
            putInt("ranks_v", 2)
            putStringSet("disabledKinds", c.disabledKinds.map { it.name }.toSet())
            putStringSet("styles", c.styles.map { "${it.key}=${it.value}" }.toSet())
            putStringSet("hiddenApps", c.hiddenApps)
        }.apply()
    }
}

/** Glow colour themes for the island's aurora and rim. AUTO follows album art and app colours. */
object IslandThemes {
    val names = linkedMapOf(
        "AUTO" to "Auto",
        "MONET" to "Wallpaper",
        "AURORA" to "Aurora",
        "SUNSET" to "Sunset",
        "OCEAN" to "Ocean",
        "EMERALD" to "Emerald",
        "GOLD" to "Gold",
        "MONO" to "Mono",
    )

    /** Fixed colour pair, or null for AUTO / MONET (resolved at runtime). */
    fun colors(theme: String): Pair<Int, Int>? = when (theme) {
        "AURORA" -> 0xFF7D5CFF.toInt() to 0xFF0A84FF.toInt()
        "SUNSET" -> 0xFFFF6B3D.toInt() to 0xFFFF2D8A.toInt()
        "OCEAN" -> 0xFF00C7FF.toInt() to 0xFF2E5BFF.toInt()
        "EMERALD" -> 0xFF30D158.toInt() to 0xFF00E5C3.toInt()
        "GOLD" -> 0xFFFFD60A.toInt() to 0xFFFF9F0A.toInt()
        "MONO" -> 0xFFFFFFFF.toInt() to 0xFF9AA0AE.toInt()
        else -> null
    }
}
