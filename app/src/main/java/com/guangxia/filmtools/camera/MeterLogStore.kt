package com.guangxia.filmtools.camera

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Rolling persistent log storing the latest [MAX_ENTRIES] (200) metering measurements on disk
 * (`<externalFilesDir>/meter-history.log`) and mirroring each record to `Log.i("GuangXiaMeter")`.
 *
 * Survives ColorOS logcat ring-buffer rollovers and app restarts so field measurements can
 * always be inspected via `adb shell cat .../files/meter-history.log`.
 */
object MeterLogStore {
    const val MAX_ENTRIES = 200
    const val FILE_NAME = "meter-history.log"
    private const val TAG = "GuangXiaMeter"

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private var cachedLines: MutableList<String>? = null
    private var cachedFilePath: String? = null

    fun logFile(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return File(dir, FILE_NAME)
    }

    fun append(context: Context, entry: String) {
        val timestamp = synchronized(lock) { timeFormat.format(Date()) }
        val line = "$timestamp | $entry"
        Log.i(TAG, line)
        synchronized(lock) {
            runCatching {
                val file = logFile(context)
                val lines = loadLinesLocked(file)
                lines.add(line)
                val trimmed = trimRingLines(lines, MAX_ENTRIES)
                cachedLines = trimmed.toMutableList()
                cachedFilePath = file.absolutePath
                file.parentFile?.mkdirs()
                file.writeText(trimmed.joinToString("\n", postfix = "\n"))
            }.onFailure { error ->
                Log.w(TAG, "Failed to persist meter log: ${error.message}")
            }
        }
    }

    fun readAll(context: Context): List<String> = synchronized(lock) {
        val file = logFile(context)
        loadLinesLocked(file).toList()
    }

    private fun loadLinesLocked(file: File): MutableList<String> {
        val existing = cachedLines
        if (existing != null && cachedFilePath == file.absolutePath) {
            return existing
        }
        val loaded = if (file.exists()) {
            runCatching {
                file.readLines().filter { it.isNotBlank() }
            }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val trimmed = trimRingLines(loaded, MAX_ENTRIES).toMutableList()
        cachedLines = trimmed
        cachedFilePath = file.absolutePath
        return trimmed
    }

    internal fun trimRingLines(lines: List<String>, maxEntries: Int = MAX_ENTRIES): List<String> {
        if (maxEntries <= 0) return emptyList()
        return if (lines.size <= maxEntries) lines else lines.takeLast(maxEntries)
    }
}
