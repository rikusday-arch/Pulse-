package com.day.auraglass

import android.app.Application
import com.day.auraglass.core.orchestrator.ActivityOrchestrator
import com.day.auraglass.settings.AuraSettings

class AuraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.install(this)
        AuraSettings.init(this)
        LiveIsland.bind()
    }
}

/** The one real island. Both services and the Studio live in this process and share it. */
object LiveIsland {
    val orchestrator = ActivityOrchestrator()
    private var bound = false

    @Synchronized
    fun bind() {
        if (bound) return
        bound = true
        orchestrator.rankOf = { kind -> AuraSettings.config.value.ranks[kind] ?: kind.defaultRank }
        orchestrator.isKindEnabled = { kind -> kind !in AuraSettings.config.value.disabledKinds }
        orchestrator.autoExpand = { k -> AuraSettings.config.value.let { c -> c.styles["ae.${k.name}"]?.let { it == "on" } ?: c.autoExpand } }
        AuraSettings.addListener { orchestrator.refresh() }
    }
}

/** Saves the last crash to a file so Studio can show it (and you can send it) on the next launch. */
object CrashGuard {
    private const val FILE = "last_crash.txt"

    fun install(app: android.app.Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                java.io.File(app.filesDir, FILE).writeText(
                    "AuraGlass 1.2 · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.MODEL}\n\n" +
                        android.util.Log.getStackTraceString(error),
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: android.content.Context): String? =
        java.io.File(context.filesDir, FILE).takeIf { it.exists() }?.readText()

    fun clear(context: android.content.Context) {
        java.io.File(context.filesDir, FILE).delete()
    }
}
