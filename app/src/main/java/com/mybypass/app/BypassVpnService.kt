package com.mybypass.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import hev.htproxy.TProxyService
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BypassVpnService : VpnService() {

    private val executor = Executors.newSingleThreadExecutor()
    private val commandGen = AtomicInteger(0)
    private var tunInterface: ParcelFileDescriptor? = null
    private var xrayProcess: Process? = null
    private var tproxyStarted = false

    override fun onCreate() {
        super.onCreate()
        initLogger(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        initLogger(applicationContext)
        val gen = commandGen.incrementAndGet()

        when (intent?.action) {
            ACTION_START -> {
                ServerScanner.cancelScan()
                val rawUri = intent.getStringExtra(EXTRA_VLESS_URI).orEmpty()
                val skipCheck = intent.getBooleanExtra(EXTRA_SKIP_CHECK, false)

                if (!ensureForeground("Подключение потоков...")) return START_NOT_STICKY
                isAutoSearching = true
                searchStatusText = "Подключение..."
                notifyState(applicationContext)

                executor.execute {
                    if (gen != commandGen.get()) return@execute
                    handleStart(gen, rawUri, skipCheck)
                }
            }

            ACTION_AUTO_CONNECT -> {
                if (!ensureForeground("Подключение...")) return START_NOT_STICKY
                isAutoSearching = true
                searchStatusText = "Проверка сервера..."
                notifyState(applicationContext)

                executor.execute {
                    if (gen != commandGen.get()) return@execute
                    handleAutoConnect(gen, forceRescan = false)
                }
            }

            ACTION_RESCAN_AND_CONNECT -> {
                if (!ensureForeground("Поиск серверов...")) return START_NOT_STICKY
                isAutoSearching = true
                searchStatusText = "Загрузка списков..."
                notifyState(applicationContext)

                executor.execute {
                    if (gen != commandGen.get()) return@execute
                    handleAutoConnect(gen, forceRescan = true)
                }
            }

            ACTION_STOP -> {
                ServerScanner.cancelScan()
                executor.execute {
                    isAutoSearching = false
                    searchStatusText = ""
                    stopTunnelInternal(stopService = true)
                }
            }
        }
        return START_STICKY
    }

    private fun handleStart(gen: Int, rawUri: String, skipCheck: Boolean) {
        try {
            stopTunnelInternal(stopService = false)
            if (gen != commandGen.get()) return

            var target = ServerScanner.loadSelectedNode(applicationContext)
            if (rawUri.isNotBlank() && target?.node?.rawUri != rawUri) {
                val parsed = VlessParser.parseVlessUri(rawUri, isCuratedSource = true)
                if (parsed != null) {
                    val savedMatch = ServerScanner.loadWorkingList(applicationContext)
                        .firstOrNull { it.node.rawUri == rawUri }
                    target = savedMatch ?: TestedNode(node = parsed, pingMs = -1L)
                }
            }

            if (target == null) {
                handleAutoConnect(gen, forceRescan = true)
                return
            }

            if (!skipCheck) {
                searchStatusText = "Проверка ${target.node.name.take(16)}..."
                updateNotification(searchStatusText)
                notifyState(applicationContext)
                log("Проверка сервера #1: ${target.shortTitle()}...")

                val livePing = ServerScanner.quickLiveCheckNode(applicationContext, target.node, 10824, timeoutMs = 2800)
                if (gen != commandGen.get()) return

                if (livePing < 0) {
                    log("Сервер не отвечает. Пробую следующий из списка...")
                    val savedList = ServerScanner.loadWorkingList(applicationContext)
                    var replacement: TestedNode? = null
                    var checked = 0
                    for (cand in savedList) {
                        if (gen != commandGen.get()) return
                        if (cand.node.rawUri == target.node.rawUri) continue
                        if (checked >= 5) break
                        checked++
                        val cp = ServerScanner.quickLiveCheckNode(applicationContext, cand.node, 10824, timeoutMs = 2800)
                        if (cp > 0) {
                            replacement = cand.copy(pingMs = cp)
                            break
                        }
                    }

                    if (replacement != null) {
                        target = replacement
                        ServerScanner.saveSelectedNode(applicationContext, replacement)
                        log("Переключился на: ${replacement.shortTitle()} (${replacement.pingMs} мс)")
                    } else {
                        isAutoSearching = false
                        searchStatusText = ""
                        log("Выбранный сервер недоступен. Нажмите «Найти рабочие серверы» или вставьте личный ключ.")
                        stopTunnelInternal(stopService = true)
                        return
                    }
                } else {
                    target = target.copy(pingMs = livePing)
                    ServerScanner.saveSelectedNode(applicationContext, target)
                    log("Сервер отвечает (${livePing} мс).")
                }
            }

            if (gen != commandGen.get()) return
            isAutoSearching = false
            searchStatusText = ""
            applyNodeConfig(target)
        } catch (e: Throwable) {
            if (gen == commandGen.get()) {
                isAutoSearching = false
                searchStatusText = ""
                log("ОШИБКА запуска: ${Log.getStackTraceString(e)}")
                stopTunnelInternal(stopService = true)
            }
        }
    }

    private fun handleAutoConnect(gen: Int, forceRescan: Boolean) {
        try {
            stopTunnelInternal(stopService = false)
            if (gen != commandGen.get()) return

            var chosen: TestedNode? = null

            if (!forceRescan) {
                val preferred = ServerScanner.loadSelectedNode(applicationContext)
                if (preferred != null) {
                    searchStatusText = "Проверка ${preferred.node.name.take(16)}..."
                    updateNotification(searchStatusText)
                    notifyState(applicationContext)
                    val livePing = ServerScanner.quickLiveCheckNode(applicationContext, preferred.node, 10825, timeoutMs = 2800)
                    if (gen != commandGen.get()) return
                    if (livePing > 0) {
                        chosen = preferred.copy(pingMs = livePing)
                        ServerScanner.saveSelectedNode(applicationContext, chosen)
                    }
                }
            }

            if (chosen == null) {
                val prevListener = ServerScanner.onProgressListener
                ServerScanner.onProgressListener = { progress ->
                    if (gen == commandGen.get()) {
                        searchStatusText = progress
                        if (progress.isNotBlank()) updateNotification(progress)
                        notifyState(applicationContext)
                    }
                    prevListener?.invoke(progress)
                }
                val found = try {
                    ServerScanner.scanAll(applicationContext)
                } finally {
                    ServerScanner.onProgressListener = prevListener
                }
                if (gen != commandGen.get()) return
                chosen = found.firstOrNull()
            }

            isAutoSearching = false
            searchStatusText = ""

            if (chosen == null) {
                log("Не удалось найти рабочий сервер. Попробуйте снова или вставьте свой ключ.")
                stopTunnelInternal(stopService = true)
                return
            }

            applyNodeConfig(chosen)
        } catch (e: Throwable) {
            if (gen == commandGen.get()) {
                isAutoSearching = false
                searchStatusText = ""
                log("ОШИБКА автоподключения: ${Log.getStackTraceString(e)}")
                stopTunnelInternal(stopService = true)
            }
        }
    }

    private fun pickAuxiliaryStreamNodes(
        primary: VlessNode,
        needMedia: Boolean,
        needTg: Boolean
    ): Pair<VlessNode?, VlessNode?> {
        if (!needMedia && !needTg) return Pair(null, null)

        val candidates = ServerScanner.loadWorkingList(applicationContext)
            .filter { it.node.rawUri != primary.rawUri }
            .sortedWith(compareByDescending<TestedNode> { it.speedKbps }.thenBy { it.pingMs })
            .take(4)

        var mediaNode: VlessNode? = null
        var tgNode: VlessNode? = null
        var checkPort = 10826

        for (cand in candidates) {
            if ((!needMedia || mediaNode != null) && (!needTg || tgNode != null)) break
            val p = ServerScanner.quickLiveCheckNode(applicationContext, cand.node, checkPort++, timeoutMs = 2400)
            if (p > 0) {
                if (needMedia && mediaNode == null) {
                    mediaNode = cand.node
                } else if (needTg && tgNode == null) {
                    tgNode = cand.node
                }
            }
        }
        return Pair(mediaNode, tgNode)
    }

    private fun applyNodeConfig(target: TestedNode) {
        val wantLocalDpi = ServerScanner.isLocalDpiEnabled(applicationContext)
        val dpiProfile = ServerScanner.getDpiProfileIndex(applicationContext)
        val onlyTargets = ServerScanner.isOnlyTargetsEnabled(applicationContext)
        val splitRu = ServerScanner.isSplitRuEnabled(applicationContext)
        val tgDirect = ServerScanner.isTgDirectEnabled(applicationContext)

        var dpiActive = false
        if (wantLocalDpi) {
            dpiActive = LocalDpiProxy.start(applicationContext, port = 1081, profileIndex = dpiProfile)
        }

        val (mediaNode, tgNode) = pickAuxiliaryStreamNodes(
            primary = target.node,
            needMedia = !dpiActive,
            needTg = !tgDirect
        )

        val configJson = VlessParser.buildXrayConfig(
            node = target.node,
            mediaNode = mediaNode,
            tgNode = tgNode,
            socksPort = 1080,
            onlyTargetServices = onlyTargets,
            splitRu = splitRu,
            useLocalDpi = dpiActive,
            dpiPort = 1081,
            tgDirect = tgDirect,
            isTestMode = false
        )
        val label = target.shortTitle()
        updateNotification(label)
        startTunnel(configJson, label, dpiActive, dpiProfile, mediaNode, tgNode, onlyTargets, tgDirect)
    }

    private fun startTunnel(
        configJson: String,
        serverName: String,
        dpiActive: Boolean,
        dpiProfile: Int,
        mediaNode: VlessNode?,
        tgNode: VlessNode?,
        onlyTargets: Boolean,
        tgDirect: Boolean
    ) {
        val xrayBin = File(applicationInfo.nativeLibraryDir, "libxray.so")
        if (!xrayBin.exists()) {
            log("ОШИБКА: не найден бинарник libxray.so")
            stopTunnelInternal(stopService = true)
            return
        }

        val xrayConfigFile = File(cacheDir, "xray_config.json")
        xrayConfigFile.writeText(configJson)

        try {
            val pb = ProcessBuilder(
                xrayBin.absolutePath,
                "run",
                "-c",
                xrayConfigFile.absolutePath
            ).redirectErrorStream(true)
            pb.environment()["TMPDIR"] = cacheDir.absolutePath
            pb.environment()["HOME"] = filesDir.absolutePath

            val proc = pb.start()
            xrayProcess = proc

            Thread {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            val txt = line.orEmpty()
                            if (txt.contains("error", true) || txt.contains("panic", true) || txt.contains("fatal", true)) {
                                log("[xray] $txt")
                            }
                        }
                    }
                    val exitCode = proc.waitFor()
                    if (isRunning) {
                        log("ВНИМАНИЕ: Xray завершился (код $exitCode)")
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()

            var portReady = false
            for (i in 0 until 15) {
                if (!proc.isAlive) break
                if (ServerScanner.tcpPing("127.0.0.1", 1080, 100) >= 0) {
                    portReady = true
                    break
                }
                Thread.sleep(100)
            }
            if (!proc.isAlive || !portReady) {
                log("ОШИБКА: Xray не открыл локальный порт 1080.")
                stopTunnelInternal(stopService = true)
                return
            }
        } catch (e: Throwable) {
            log("ОШИБКА запуска Xray: ${e.message}")
            stopTunnelInternal(stopService = true)
            return
        }

        val builder = Builder()
            .setSession("VPN дяди Андрея")
            .setMtu(1400)
            .addAddress("10.10.10.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        tunInterface = try {
            builder.establish()
        } catch (e: Throwable) {
            log("ОШИБКА создания TUN: ${e.message}")
            null
        }

        if (tunInterface == null) {
            log("ОШИБКА: система не выдала TUN-интерфейс.")
            stopTunnelInternal(stopService = true)
            return
        }

        val tunFd = tunInterface!!.fd
        val tproxyConfig = File(cacheDir, "tproxy.yml")
        tproxyConfig.writeText(
            """
            tunnel:
              mtu: 1400
              ipv4: 10.10.10.2
            socks5:
              port: 1080
              address: 127.0.0.1
              udp: 'udp'
            misc:
              task-stack-size: 86016
              tcp-buffer-size: 65536
              udp-copy-buffer-nums: 10
              connect-timeout: 10000
              tcp-read-write-timeout: 300000
              udp-read-write-timeout: 60000
              log-level: error
            """.trimIndent()
        )

        try {
            val ok = TProxyService.TProxyStartService(tproxyConfig.absolutePath, tunFd)
            if (!ok) {
                log("ОШИБКА: hev-socks5-tunnel не смог запуститься.")
                stopTunnelInternal(stopService = true)
                return
            }
            tproxyStarted = true
            isRunning = true
            activeServerName = serverName
            updateNotification(serverName)
            notifyState(applicationContext)

            val ytLine = when {
                dpiActive -> "Нативный ByeDPI (DPI ${dpiProfile + 1}, без прокси)"
                mediaNode != null -> "Отдельный сервер #2 (${mediaNode.name.take(18)})"
                else -> "Сервер #1"
            }
            val tgLine = when {
                tgDirect -> "Напрямую (Direct)"
                tgNode != null -> "Отдельный сервер #3 (${tgNode.name.take(18)})"
                mediaNode != null -> "Сервер #2"
                else -> "Сервер #1"
            }
            val restLine = if (onlyTargets) "Напрямую (Direct)" else "Сервер #1"
            log(
                "Потоки активны:\n" +
                    " • YouTube -> $ytLine\n" +
                    " • Meta -> Сервер #1 ($serverName)\n" +
                    " • Telegram -> $tgLine\n" +
                    " • РФ и остальное -> $restLine"
            )
        } catch (e: Throwable) {
            log("ОШИБКА туннеля: ${e.javaClass.simpleName}: ${e.message}")
            stopTunnelInternal(stopService = true)
        }
    }

    private fun stopTunnelInternal(stopService: Boolean) {
        LocalDpiProxy.stop()

        if (tproxyStarted) {
            try {
                TProxyService.TProxyStopService()
            } catch (_: Throwable) {
            }
            tproxyStarted = false
        }

        val oldProc = xrayProcess
        xrayProcess = null
        if (oldProc != null) {
            try { oldProc.destroy() } catch (_: Exception) {}
            try {
                if (!oldProc.waitFor(250, TimeUnit.MILLISECONDS)) {
                    oldProc.destroyForcibly()
                    oldProc.waitFor(250, TimeUnit.MILLISECONDS)
                }
            } catch (_: Exception) {
                try { oldProc.destroyForcibly() } catch (_: Exception) {}
            }
        }

        try {
            tunInterface?.close()
        } catch (_: Exception) {
        }
        tunInterface = null

        val wasRunning = isRunning
        isRunning = false
        activeServerName = ""

        if (stopService) {
            isAutoSearching = false
            searchStatusText = ""
            if (wasRunning) log("VPN отключён.")
            notifyState(applicationContext)
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {
            }
            stopSelf()
        } else {
            notifyState(applicationContext)
        }
    }

    private fun ensureForeground(text: String): Boolean {
        return try {
            val notification = buildNotification(text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, notification)
            }
            true
        } catch (e: Throwable) {
            log("ОШИБКА уведомления: ${e.message}")
            stopSelf()
            false
        }
    }

    private fun updateNotification(text: String) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(1, buildNotification(text))
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(text: String): Notification {
        val channelId = "mybypass_vpn_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "VPN дяди Андрея",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle(if (isAutoSearching) "VPN дяди Андрея — Подбор" else "VPN дяди Андрея")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    override fun onRevoke() {
        log("VPN отозван системой.")
        ServerScanner.cancelScan()
        executor.execute { stopTunnelInternal(stopService = true) }
        super.onRevoke()
    }

    override fun onDestroy() {
        ServerScanner.cancelScan()
        executor.execute {
            if (isRunning || tunInterface != null || xrayProcess != null || LocalDpiProxy.isRunning()) {
                stopTunnelInternal(stopService = false)
            }
        }
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.mybypass.app.START"
        const val ACTION_STOP = "com.mybypass.app.STOP"
        const val ACTION_AUTO_CONNECT = "com.mybypass.app.AUTO_CONNECT"
        const val ACTION_RESCAN_AND_CONNECT = "com.mybypass.app.RESCAN_AND_CONNECT"
        const val EXTRA_VLESS_URI = "extra_vless_uri"
        const val EXTRA_SKIP_CHECK = "extra_skip_check"

        private const val LOG_FILE_NAME = "last_log.txt"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isAutoSearching: Boolean = false
            private set

        @Volatile
        var searchStatusText: String = ""
            private set

        @Volatile
        var activeServerName: String = ""
            private set

        private var appFilesDir: File? = null
        private val crashHandlerInstalled = AtomicBoolean(false)
        private val logLines = ArrayDeque<String>()
        @Volatile
        private var lastUiLogTime = 0L

        var onStateListener: ((Boolean) -> Unit)? = null
        var onLogListener: ((String) -> Unit)? = null

        @Synchronized
        fun initLogger(context: Context) {
            val dir = context.applicationContext.filesDir
            if (appFilesDir == null) {
                appFilesDir = dir
                val file = File(dir, LOG_FILE_NAME)
                if (file.exists() && logLines.isEmpty()) {
                    try {
                        file.readLines().takeLast(100).forEach { logLines.addLast(it) }
                    } catch (_: Exception) {
                    }
                }
            }
            if (crashHandlerInstalled.compareAndSet(false, true)) {
                val prev = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    try {
                        log("CRASH [${thread.name}]: ${throwable.message}")
                    } catch (_: Throwable) {
                    }
                    prev?.uncaughtException(thread, throwable)
                }
            }
        }

        @Synchronized
        fun getLogs(): String = logLines.joinToString("\n")

        @Synchronized
        fun getDiagnosticsReport(context: Context): String {
            initLogger(context)
            val sb = StringBuilder()
            val saved = getLogs()
            if (saved.isNotEmpty()) sb.append(saved).append("\n")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                    val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 2)
                    val crashInfo = reasons.firstOrNull {
                        it.reason == ApplicationExitInfo.REASON_CRASH ||
                            it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                    }
                    if (crashInfo != null) {
                        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                            .format(Date(crashInfo.timestamp))
                        sb.append("\n--- ExitInfo ($timeStr): status=${crashInfo.status} ---\n")
                    }
                } catch (_: Exception) {
                }
            }
            return sb.toString().trim().ifEmpty { "Нажмите «Найти рабочие серверы» или вставьте личный ключ VLESS / Trojan." }
        }

        @Synchronized
        fun log(msg: String) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            val entry = "[$time] $msg"
            logLines.addLast(entry)
            while (logLines.size > 100) logLines.removeFirst()

            try {
                appFilesDir?.let { dir ->
                    FileOutputStream(File(dir, LOG_FILE_NAME), true).use { fos ->
                        fos.write("$entry\n".toByteArray(Charsets.UTF_8))
                    }
                }
            } catch (_: Exception) {
            }

            val now = System.currentTimeMillis()
            if (now - lastUiLogTime >= 200L) {
                lastUiLogTime = now
                onLogListener?.invoke(getLogs())
            }
        }

        private fun notifyState(context: Context) {
            onStateListener?.invoke(isRunning)
            BypassTileService.requestAllTilesUpdate(context)
        }
    }
}
