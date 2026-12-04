package com.mybypass.app

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object LocalDpiProxy {

    val PROFILE_NAMES = listOf(
        "DPI 1: Split + TLS-Rec (быстрый старт)",
        "DPI 2: Disorder + OOB (универсальный)",
        "DPI 3: Мульти-авто (Split + OOB + Fake)"
    )

    private val running = AtomicBoolean(false)
    private var nativeProcess: Process? = null

    var currentProfile: Int = 0
        private set

    fun isRunning(): Boolean = running.get() && nativeProcess?.isAlive == true

    fun start(context: Context, port: Int = 1081, profileIndex: Int = 0): Boolean {
        stop()
        currentProfile = profileIndex.coerceIn(0, PROFILE_NAMES.lastIndex)

        val nativeBin = File(context.applicationInfo.nativeLibraryDir, "libciadpi.so")
        if (!nativeBin.exists()) {
            BypassVpnService.log("ByeDPI: бинарник libciadpi.so не найден.")
            return false
        }

        val args = when (currentProfile) {
            0 -> listOf(
                nativeBin.absolutePath, "-i", "127.0.0.1", "-p", port.toString(),
                "--split", "1", "--tlsrec", "1+s", "--auto=torst"
            )
            1 -> listOf(
                nativeBin.absolutePath, "-i", "127.0.0.1", "-p", port.toString(),
                "--disorder", "1", "--oob", "1", "--auto=torst"
            )
            else -> listOf(
                nativeBin.absolutePath, "-i", "127.0.0.1", "-p", port.toString(),
                "--split", "1", "--oob", "1", "--auto=r",
                "--oob", "1", "--auto=t",
                "--fake", "-1", "--ttl", "8", "--tlsrec", "1+s", "--auto=s"
            )
        }

        return try {
            val pb = ProcessBuilder(args).redirectErrorStream(true)
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            pb.environment()["HOME"] = context.filesDir.absolutePath

            val proc = pb.start()
            nativeProcess = proc

            Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val txt = line.orEmpty()
                            if (txt.contains("error", true) || txt.contains("invalid", true) || txt.contains("fail", true)) {
                                BypassVpnService.log("[byedpi] $txt")
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()

            for (i in 0 until 12) {
                if (!proc.isAlive) {
                    BypassVpnService.log("ByeDPI завершился при старте (профиль #${currentProfile + 1}).")
                    stop()
                    return false
                }
                if (ServerScanner.tcpPing("127.0.0.1", port, 80) >= 0) {
                    running.set(true)
                    return true
                }
                Thread.sleep(60)
            }
            BypassVpnService.log("ByeDPI не открыл порт $port.")
            stop()
            false
        } catch (e: Exception) {
            BypassVpnService.log("Ошибка запуска ByeDPI: ${e.message}")
            stop()
            false
        }
    }

    fun stop() {
        running.set(false)
        val p = nativeProcess
        nativeProcess = null
        if (p != null) {
            try { p.destroy() } catch (_: Exception) {}
            try {
                if (!p.waitFor(150, TimeUnit.MILLISECONDS)) {
                    p.destroyForcibly()
                    p.waitFor(150, TimeUnit.MILLISECONDS)
                }
            } catch (_: Exception) {
                try { p.destroyForcibly() } catch (_: Exception) {}
            }
        }
    }
}
