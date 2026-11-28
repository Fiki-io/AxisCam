package com.example

import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import com.example.ui.crash.CrashReportActivity
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

class AxisCamApplication : Application() {

    private val isHandlingCrash = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            handleUncaughtException(thread, throwable, previousHandler)
        }
    }

    private fun handleUncaughtException(
        thread: Thread,
        throwable: Throwable,
        previousHandler: Thread.UncaughtExceptionHandler?,
    ) {
        if (!isHandlingCrash.compareAndSet(false, true)) {
            previousHandler?.uncaughtException(thread, throwable)
            return
        }

        val report = buildCrashReport(thread, throwable)
        Log.e(TAG, report)

        runCatching {
            val crashFile = File(cacheDir, CRASH_LOG_FILENAME)
            crashFile.writeText(report)
        }

        val launched = runCatching {
            val intent = Intent(this, CrashReportActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
                putExtra(CrashReportActivity.EXTRA_CRASH_REPORT, report.take(MAX_INTENT_CHARS))
            }
            startActivity(intent)
            true
        }.getOrDefault(false)

        if (launched) {
            Process.killProcess(Process.myPid())
            exitProcess(10)
        } else {
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun buildCrashReport(thread: Thread, throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        return buildString {
            appendLine("AxisCam Crash Report")
            appendLine("Time: $time")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT}, Android ${Build.VERSION.RELEASE})")
            appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("Thread: ${thread.name}")
            appendLine("----------------------------------------")
            append(sw.toString())
        }
    }

    companion object {
        const val CRASH_LOG_FILENAME = "last_crash_report.txt"
        private const val MAX_INTENT_CHARS = 32_000
        private const val TAG = "AxisCamCrash"
    }
}
