package com.sayuki.dangolabs.ide

import android.app.Application
import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class DangoApplication : Application()

object Sandbox {
    private val lock = Any()
    @Volatile private var ready = false

    suspend fun prepare(context: Context) = withContext(Dispatchers.IO) {
        if (ready) return@withContext
        synchronized(lock) {
            if (ready) return@synchronized
            val home = File(context.filesDir, "home").apply { mkdirs() }
            val prefix = File(context.filesDir, "prefix").apply { mkdirs() }
            val bin = File(prefix, "bin").apply { mkdirs() }
            File(home, ".dango").mkdirs()
            File(context.cacheDir, "tmp").mkdirs()
            val dango = File(context.applicationInfo.nativeLibraryDir, "libdango_cli.so")
            if (dango.exists()) link(dango, File(bin, "dango"))
            val toybox = File("/system/bin/toybox")
            if (toybox.exists()) {
                val applets = listOf("sh", "ls", "cp", "mv", "rm", "mkdir", "rmdir", "cat", "grep", "sed", "awk", "find", "xargs", "tar", "gzip", "gunzip", "sha256sum", "ps", "kill", "top", "df", "du", "uname", "id", "chmod", "chown", "ln", "pwd", "which", "env", "sleep", "touch", "head", "tail", "sort", "uniq", "wc", "date", "clear", "reset")
                for (applet in applets) link(toybox, File(bin, applet))
            }
            ready = true
        }
    }

    private fun link(target: File, destination: File) {
        if (destination.exists()) return
        try {
            Os.symlink(target.absolutePath, destination.absolutePath)
        } catch (_: Exception) {
            destination.delete()
        }
    }

    fun home(context: Context) = File(context.filesDir, "home")
    fun prefix(context: Context) = File(context.filesDir, "prefix")
    fun workspace(context: Context) = File(context.filesDir, "workspace").apply { mkdirs() }
    fun repositories(context: Context) = File(home(context), ".dango/repositories.json")

    fun terminalConfiguration(context: Context, columns: Int = 100, rows: Int = 30): TerminalConfiguration {
        val prefix = prefix(context)
        val path = listOf(
            File(prefix, "bin").absolutePath,
            context.applicationInfo.nativeLibraryDir,
            "/system/bin",
            "/system/xbin",
        ).joinToString(":")
        val environment = mapOf(
            "HOME" to home(context).absolutePath,
            "PREFIX" to prefix.absolutePath,
            "PATH" to path,
            "TMPDIR" to File(context.cacheDir, "tmp").absolutePath,
            "LANG" to "C.UTF-8",
            "SHELL" to "/system/bin/sh",
            "USER" to "dango",
            "ANDROID_ROOT" to "/system",
            "ANDROID_DATA" to "/data",
        ).map { listOf(it.key, it.value) }
        return TerminalConfiguration("/system/bin/sh", listOf("-i"), workspace(context).absolutePath, environment, columns, rows)
    }
}
