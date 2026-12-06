package com.richorama.podcaster

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

internal object CrashReport {
    private const val FILE_NAME = "last-crash.txt"

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter()
                error.printStackTrace(PrintWriter(trace))
                File(context.noBackupFilesDir, FILE_NAME).writeText(trace.toString().take(32_000))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun read(context: Context): String? =
        runCatching { File(context.noBackupFilesDir, FILE_NAME).readText() }.getOrNull()

    fun clear(context: Context) {
        File(context.noBackupFilesDir, FILE_NAME).delete()
    }
}
