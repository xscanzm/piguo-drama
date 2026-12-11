// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import android.content.Context
import android.os.Build
import io.github.hongguo.mobile.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CrashDiagnostics {
    private const val FILE_NAME = "last_crash.txt"
    private const val MAX_REPORT_CHARS = 12_000

    private val SESSION_COOKIE_REGEX = Regex(
        """(?i)\b(sessionid|sessionid_ss|passport_csrf_token|passport_csrf_token_default|x-tt-token|ttwid|sid_tt|uid_tt|token)\s*[:=]\s*([^\s;,&"']+)"""
    )
    private val HEADER_COOKIE_REGEX = Regex("""(?im)^(\s*(?:cookie|set-cookie|authorization|x-tt-token)\s*:\s*)(.+)$""")
    private val PHONE_REGEX = Regex("""(?<!\d)(?:\+?86)?(1[3-9]\d)\d{4}(\d{4})(?!\d)""")

    @Volatile
    private var installed = false

    fun crashFile(context: Context): File =
        File(File(context.filesDir, "hongguo_store"), FILE_NAME)

    fun sanitizeCrashText(raw: String): String {
        if (raw.isBlank()) return ""
        var out = raw
        out = HEADER_COOKIE_REGEX.replace(out) { m -> "${m.groupValues[1]}<redacted>" }
        out = SESSION_COOKIE_REGEX.replace(out) { m -> "${m.groupValues[1]}=<redacted>" }
        out = PHONE_REGEX.replace(out) { m -> "${m.groupValues[1]}****${m.groupValues[2]}" }
        return if (out.length > MAX_REPORT_CHARS) {
            out.take(MAX_REPORT_CHARS) + "\n... [truncated]"
        } else {
            out
        }
    }

    fun formatCrashReport(
        threadName: String,
        throwable: Throwable,
        versionName: String = BuildConfig.VERSION_NAME,
        versionCode: Int = BuildConfig.VERSION_CODE,
        sdkInt: Int = Build.VERSION.SDK_INT,
        deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val timeStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(nowMs))
        val raw = buildString {
            appendLine("App: 皮果刷剧 v$versionName ($versionCode)")
            appendLine("Time: $timeStr")
            appendLine("Android: SDK $sdkInt | Device: $deviceModel")
            appendLine("Thread: $threadName")
            appendLine("---")
            append(sw.toString())
        }
        return sanitizeCrashText(raw)
    }

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appCtx = context.applicationContext
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val report = formatCrashReport(thread.name, throwable)
                    crashFile(appCtx).openOutputStreamEnsuringParent().use { out ->
                        out.write(report.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    }
                }
                prev?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun readLastCrash(context: Context): String? {
        val f = crashFile(context)
        if (!f.exists() || !f.isFile) return null
        return runCatching { f.readText(StandardCharsets.UTF_8).trim().takeIf { it.isNotEmpty() } }.getOrNull()
    }

    fun clearLastCrash(context: Context) {
        runCatching {
            val f = crashFile(context)
            if (f.exists()) f.delete()
        }
    }
}
