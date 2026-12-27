package cz.marek.tvwatch

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Poslední pád aplikace se uloží do souboru; v Nastavení jde zkopírovat a poslat. */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val v = app.packageManager.getPackageInfo(app.packageName, 0).versionName
                val rt = Runtime.getRuntime()
                file(app).writeText(
                    "TV Watch $v, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\n" +
                        SimpleDateFormat("d.M.yyyy HH:mm:ss", Locale.US).format(Date()) + ", vlákno ${t.name}, paměť " +
                        "${(rt.totalMemory() - rt.freeMemory()) / 1_000_000}/${rt.maxMemory() / 1_000_000} MB\n" +
                        e.stackTraceToString().take(12_000)
                )
            } catch (_: Throwable) {
            }
            old?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String = try { file(ctx).readText() } catch (_: Exception) { "" }
    fun clear(ctx: Context) { file(ctx).delete() }
}
