package com.mybypass.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class TestedNode(
    val node: VlessNode,
    val pingMs: Long,
    val speedKbps: Long = 0L,
    val ytOk: Boolean = false,
    val metaOk: Boolean = false,
    val tgOk: Boolean = false
) {
    val allThreeWork: Boolean
        get() = ytOk && metaOk && tgOk

    val openCount: Int
        get() = (if (ytOk) 1 else 0) + (if (metaOk) 1 else 0) + (if (tgOk) 1 else 0)

    val isModernProtocol: Boolean
        get() = node.protocol == "vless" || node.protocol == "trojan"

    fun speedLabel(): String {
        if (speedKbps <= 0L) return ""
        val mbps = speedKbps / 1000.0
        return if (mbps >= 1.0) {
            String.format(Locale.US, "%.1f Мбит/с", mbps)
        } else {
            "$speedKbps Кбит/с"
        }
    }

    fun priorityTier(): Int {
        val goodSpeed = speedKbps == 0L || speedKbps >= 500L
        return when {
            isModernProtocol && allThreeWork && goodSpeed -> 0
            isModernProtocol && allThreeWork -> 1
            isModernProtocol && openCount >= 2 -> 2
            allThreeWork && goodSpeed -> 3
            isModernProtocol && openCount == 1 -> 4
            else -> 5
        }
    }

    fun capabilitiesTag(): String {
        val tags = mutableListOf<String>()
        if (ytOk) tags.add("YouTube")
        if (metaOk) tags.add("Meta")
        if (tgOk) tags.add("Telegram")
        return if (tags.isEmpty()) "Базовый" else tags.joinToString(" • ")
    }

    fun shortTitle(): String {
        val sp = speedLabel()
        val spPart = if (sp.isNotEmpty()) " • $sp" else ""
        return "${node.name.take(22)} (${capabilitiesTag()})$spPart"
    }

    fun listItemLabel(index: Int, isSelected: Boolean): String {
        val mark = if (isSelected) "● " else "○ "
        val sp = speedLabel()
        val metrics = buildString {
            if (pingMs > 0) append("${pingMs} мс")
            if (sp.isNotEmpty()) {
                if (isNotEmpty()) append(" • ")
                append(sp)
            }
            if (isEmpty()) append("без замера")
        }
        return "$mark#${index + 1}  ${node.name.take(26)}\n" +
            "    ${capabilitiesTag()}  |  $metrics  |  ${node.protocol}/${node.security}"
    }
}

object ServerScanner {

    const val PREFS_NAME = "xray_prefs"

    private val scanningFlag = AtomicBoolean(false)
    private val cancelFlag = AtomicBoolean(false)

    val isScanning: Boolean
        get() = scanningFlag.get()

    var onProgressListener: ((String) -> Unit)? = null
    var onListUpdatedListener: ((List<TestedNode>) -> Unit)? = null

    fun cancelScan() {
        cancelFlag.set(true)
    }

    fun getDefaultSubText(): String = VlessParser.ALL_FREE_URLS.joinToString("\n")

    fun getSavedSubText(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString("sub_url", "").orEmpty()
        if (saved.isBlank()) return getDefaultSubText()
        if (saved.contains("Leon406", true)) {
            val fresh = getDefaultSubText()
            prefs.edit().putString("sub_url", fresh).apply()
            return fresh
        }
        val deduped = saved.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (deduped.isNotEmpty()) deduped.joinToString("\n") else getDefaultSubText()
    }

    fun isLocalDpiEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean("local_dpi", true)

    fun getDpiProfileIndex(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt("dpi_profile", 0)

    fun isOnlyTargetsEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean("only_targets", true)

    fun isSplitRuEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean("split_ru", true)

    fun isTgDirectEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean("tg_direct", false)

    fun hasForeignVpnActive(context: Context): Boolean {
        if (BypassVpnService.isRunning) return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun saveWorkingList(context: Context, list: List<TestedNode>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(JSONObject().apply {
                put("uri", item.node.rawUri)
                put("ping", item.pingMs)
                put("speed", item.speedKbps)
                put("yt", item.ytOk)
                put("meta", item.metaOk)
                put("tg", item.tgOk)
            })
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("working_nodes_json", arr.toString())
            .apply()
        onListUpdatedListener?.invoke(list)
    }

    fun loadWorkingList(context: Context): MutableList<TestedNode> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("working_nodes_json", "").orEmpty()
        if (raw.isBlank()) return mutableListOf()
        val result = mutableListOf<TestedNode>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val node = VlessParser.parseVlessUri(obj.optString("uri")) ?: continue
                result.add(
                    TestedNode(
                        node = node,
                        pingMs = obj.optLong("ping", -1L),
                        speedKbps = obj.optLong("speed", 0L),
                        ytOk = obj.optBoolean("yt", false),
                        metaOk = obj.optBoolean("meta", false),
                        tgOk = obj.optBoolean("tg", false)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return result
    }

    fun saveSelectedNode(context: Context, tested: TestedNode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("selected_vless", tested.node.rawUri)
            .apply()
    }

    fun loadSelectedNode(context: Context): TestedNode? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val uri = prefs.getString("selected_vless", "").orEmpty()
        val list = loadWorkingList(context)
        if (uri.isNotBlank()) {
            list.firstOrNull { it.node.rawUri == uri }?.let { return it }
            VlessParser.parseVlessUri(uri, isCuratedSource = true)?.let { parsed ->
                return TestedNode(node = parsed, pingMs = -1L)
            }
        }
        return list.firstOrNull()
    }

    fun quickLiveCheckNode(context: Context, node: VlessNode, tempPort: Int, timeoutMs: Int = 2800): Long {
        val xrayBin = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        if (!xrayBin.exists()) return -1L

        val testConfigFile = File(context.cacheDir, "xray_live_$tempPort.json")
        testConfigFile.writeText(
            VlessParser.buildXrayConfig(node = node, socksPort = tempPort, useLocalDpi = false, isTestMode = true)
        )

        var proc: Process? = null
        return try {
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", testConfigFile.absolutePath)
                .redirectErrorStream(true)
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            pb.environment()["HOME"] = context.filesDir.absolutePath
            proc = pb.start()

            var portReady = false
            for (i in 0 until 10) {
                if (!proc.isAlive) return -1L
                if (tcpPing("127.0.0.1", tempPort, 100) >= 0) {
                    portReady = true
                    break
                }
                Thread.sleep(100)
            }
            if (!portReady) return -1L

            val start = System.currentTimeMillis()
            val (resp, _) = socks5hHttpsGet(tempPort, "www.gstatic.com", "/generate_204", timeoutMs, maxBodyBytes = 0)
            if (resp != null && resp.code in 200..399) {
                (System.currentTimeMillis() - start).coerceAtLeast(1L)
            } else {
                -1L
            }
        } catch (_: Exception) {
            -1L
        } finally {
            stopProcessQuietly(proc)
            try { testConfigFile.delete() } catch (_: Exception) {}
        }
    }

    fun scanAll(
        context: Context,
        rawInput: String = getSavedSubText(context)
    ): List<TestedNode> {
        if (!scanningFlag.compareAndSet(false, true)) {
            return loadWorkingList(context)
        }
        cancelFlag.set(false)

        try {
            if (hasForeignVpnActive(context)) {
                BypassVpnService.log("ВНИМАНИЕ: на телефоне включён сторонний VPN. Отключите его перед поиском.")
            }

            val lines = rawInput.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val allParsed = LinkedHashMap<String, VlessNode>()

            val urls = lines.filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            val directUris = lines.filter {
                it.startsWith("vless://", true) ||
                    it.startsWith("trojan://", true) ||
                    it.startsWith("ss://", true)
            }

            directUris.forEach { uri ->
                VlessParser.parseVlessUri(uri, isCuratedSource = true)?.let { n ->
                    allParsed["${n.protocol}:${n.host}:${n.port}:${n.uuid}:${n.password}"] = n
                }
            }

            if (urls.isNotEmpty() && !cancelFlag.get()) {
                notifyProgress("Загрузка списков (${urls.size})...")
                BypassVpnService.log("Загрузка ${urls.size} источников...")
                val dlPool = Executors.newFixedThreadPool(minOf(urls.size, 6))
                try {
                    val futures = urls.map { u ->
                        dlPool.submit(Callable {
                            if (cancelFlag.get()) return@Callable emptyList<VlessNode>()
                            try {
                                val txt = downloadText(u)
                                val curated = VlessParser.isCuratedUrl(u)
                                val parsed = VlessParser.parseSubscription(txt, curated)
                                BypassVpnService.log("  + ${parsed.size} ключей из ${u.substringAfterLast('/')}")
                                parsed
                            } catch (e: Exception) {
                                BypassVpnService.log("  ! Ошибка ${u.substringAfterLast('/')}: ${e.message}")
                                emptyList<VlessNode>()
                            }
                        })
                    }
                    futures.forEach { f ->
                        f.get().forEach { n ->
                            val key = "${n.protocol}:${n.host}:${n.port}:${n.uuid}:${n.password}"
                            val prev = allParsed[key]
                            if (prev == null || (n.isCurated && !prev.isCurated)) {
                                allParsed[key] = n
                            }
                        }
                    }
                } finally {
                    dlPool.shutdownNow()
                }
            }

            if (cancelFlag.get()) return emptyList()

            val uniqueNodes = allParsed.values.toList()
            BypassVpnService.log("Валидных ключей: ${uniqueNodes.size}")
            if (uniqueNodes.isEmpty()) {
                BypassVpnService.log("Подходящих ключей не найдено.")
                return emptyList()
            }

            // Приоритет современным VLESS/Trojan перед устаревшими медленными Shadowsocks
            val vlessCurated = uniqueNodes.filter { it.isCurated && it.protocol != "shadowsocks" }.shuffled().take(260)
            val vlessForeign = uniqueNodes.filter { !it.isCurated && it.protocol != "shadowsocks" }.shuffled().take(120)
            val ssFallback = uniqueNodes.filter { it.protocol == "shadowsocks" }.shuffled().take(40)
            val candidates = (vlessCurated + vlessForeign + ssFallback).distinctBy { it.rawUri }

            notifyProgress("TCP-проверка ${candidates.size} узлов...")
            BypassVpnService.log("Этап 1/2: TCP-проверка ${candidates.size} узлов (приоритет VLESS/Trojan)...")
            val tcpPool = Executors.newFixedThreadPool(36)
            val tcpAlive = try {
                val futures = candidates.map { node ->
                    tcpPool.submit(Callable {
                        if (cancelFlag.get()) return@Callable null
                        val ping = tcpPing(node.host, node.port, 1100)
                        if (ping in 0..1300) node to ping else null
                    })
                }
                futures.mapNotNull {
                    try { it.get() } catch (_: Exception) { null }
                }
            } finally {
                tcpPool.shutdownNow()
            }

            if (cancelFlag.get()) return emptyList()
            BypassVpnService.log("Ответили по TCP: ${tcpAlive.size}. Этап 2/2: проверка YouTube, Meta, Telegram и скорости...")
            if (tcpAlive.isEmpty()) return emptyList()

            val modernCurated = tcpAlive.filter { it.first.isCurated && it.first.protocol != "shadowsocks" }.map { it.first }.shuffled()
            val modernForeign = tcpAlive.filter { !it.first.isCurated && it.first.protocol != "shadowsocks" }.map { it.first }.shuffled()
            val ssAlive = tcpAlive.filter { it.first.protocol == "shadowsocks" }.map { it.first }.shuffled()

            val ordered = ArrayList<VlessNode>()
            var iCur = 0
            var iFor = 0
            while ((iCur < modernCurated.size || iFor < modernForeign.size) && ordered.size < 180) {
                repeat(2) { if (iCur < modernCurated.size && ordered.size < 180) ordered.add(modernCurated[iCur++]) }
                if (iFor < modernForeign.size && ordered.size < 180) ordered.add(modernForeign[iFor++])
            }
            for (s in ssAlive) {
                if (ordered.size >= 200) break
                ordered.add(s)
            }

            val verified = Collections.synchronizedList(mutableListOf<TestedNode>())
            val slowFallback = Collections.synchronizedList(mutableListOf<TestedNode>())
            val fastCount = AtomicInteger(0)
            val doneCount = AtomicInteger(0)
            val firstDiagErr = AtomicReference<String?>(null)

            val batchSize = 20
            var batchPortBase = 10900
            val batches = ordered.chunked(batchSize)

            for (batch in batches) {
                if (cancelFlag.get()) break
                if (fastCount.get() >= 6 || verified.size >= 12) break

                testBatch(
                    context = context,
                    batch = batch,
                    basePort = batchPortBase,
                    totalPlanned = ordered.size,
                    verified = verified,
                    slowFallback = slowFallback,
                    fastCount = fastCount,
                    doneCount = doneCount,
                    firstDiagErr = firstDiagErr
                )
                batchPortBase += batch.size
            }

            if (cancelFlag.get()) return emptyList()

            val finalPool = if (verified.isNotEmpty()) verified else slowFallback
            if (finalPool.isEmpty()) {
                BypassVpnService.log("Рабочих серверов не найдено. Попробуйте снова или вставьте свой ключ.")
                firstDiagErr.get()?.let { err ->
                    BypassVpnService.log("Последняя ошибка: $err")
                }
                return emptyList()
            }

            val sorted = finalPool.sortedWith(
                compareBy<TestedNode>({ it.priorityTier() }, { -it.speedKbps }, { it.pingMs })
            ).take(15)

            saveWorkingList(context, sorted)
            saveSelectedNode(context, sorted[0])

            val best = sorted[0]
            BypassVpnService.log(
                "Готово! Найдено серверов: ${sorted.size}. " +
                    "Лучший: ${best.shortTitle()} • ${best.pingMs} мс"
            )
            return sorted
        } finally {
            scanningFlag.set(false)
            notifyProgress("")
        }
    }

    private fun testBatch(
        context: Context,
        batch: List<VlessNode>,
        basePort: Int,
        totalPlanned: Int,
        verified: MutableList<TestedNode>,
        slowFallback: MutableList<TestedNode>,
        fastCount: AtomicInteger,
        doneCount: AtomicInteger,
        firstDiagErr: AtomicReference<String?>
    ) {
        if (batch.isEmpty() || cancelFlag.get()) return

        val xrayBin = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        if (!xrayBin.exists()) {
            firstDiagErr.compareAndSet(null, "не найден libxray.so")
            return
        }

        val testConfigFile = File(context.cacheDir, "xray_batch_$basePort.json")
        testConfigFile.writeText(VlessParser.buildBatchTestConfig(batch, basePort))

        var proc: Process? = null
        try {
            val pb = ProcessBuilder(xrayBin.absolutePath, "run", "-c", testConfigFile.absolutePath)
                .redirectErrorStream(true)
            pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
            pb.environment()["HOME"] = context.filesDir.absolutePath
            proc = pb.start()

            var portReady = false
            for (i in 0 until 12) {
                if (cancelFlag.get()) return
                if (!proc.isAlive) {
                    val out = try { proc.inputStream.bufferedReader().readText().take(200) } catch (_: Exception) { "" }
                    if (batch.size > 1) {
                        val mid = batch.size / 2
                        testBatch(context, batch.subList(0, mid), basePort, totalPlanned, verified, slowFallback, fastCount, doneCount, firstDiagErr)
                        testBatch(context, batch.subList(mid, batch.size), basePort + mid, totalPlanned, verified, slowFallback, fastCount, doneCount, firstDiagErr)
                    } else {
                        firstDiagErr.compareAndSet(null, "xray error: $out")
                        doneCount.incrementAndGet()
                    }
                    return
                }
                if (tcpPing("127.0.0.1", basePort, 100) >= 0) {
                    portReady = true
                    break
                }
                Thread.sleep(100)
            }
            if (!portReady) {
                firstDiagErr.compareAndSet(null, "xray не открыл порт $basePort")
                doneCount.addAndGet(batch.size)
                return
            }

            val gatePool = Executors.newFixedThreadPool(minOf(batch.size, 10))
            val aliveInBatch = Collections.synchronizedList(mutableListOf<Triple<VlessNode, Int, Long>>())
            try {
                val gateTasks = batch.mapIndexed { idx, node ->
                    gatePool.submit {
                        if (cancelFlag.get()) return@submit
                        val port = basePort + idx
                        val t0 = System.currentTimeMillis()
                        val (resp, err) = socks5hHttpsGet(port, "www.gstatic.com", "/generate_204", 2200, maxBodyBytes = 0)
                        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                        val done = doneCount.incrementAndGet()

                        if (resp != null && resp.code in 200..399 && dt <= 2400L) {
                            aliveInBatch.add(Triple(node, port, dt))
                        } else if (!err.isNullOrBlank()) {
                            firstDiagErr.compareAndSet(null, "${node.host}: $err")
                        }

                        if (done % 10 == 0 || done == totalPlanned) {
                            notifyProgress("Проверка $done/$totalPlanned (быстрых: ${verified.size})")
                        }
                    }
                }
                gateTasks.forEach {
                    try { it.get() } catch (_: Exception) {}
                }
            } finally {
                gatePool.shutdownNow()
            }

            if (aliveInBatch.isEmpty() || cancelFlag.get()) return

            val deepPool = Executors.newFixedThreadPool(minOf(aliveInBatch.size, 4))
            try {
                val deepTasks = aliveInBatch.map { (node, port, pingMs) ->
                    deepPool.submit {
                        if (cancelFlag.get()) return@submit
                        val tested = probeTargetServices(node, port, pingMs)
                        if (tested != null) {
                            val sp = tested.speedLabel().let { if (it.isNotEmpty()) " • $it" else "" }
                            if (tested.speedKbps == 0L || tested.speedKbps >= 150L) {
                                verified.add(tested)
                                if (tested.speedKbps >= 500L && tested.allThreeWork) fastCount.incrementAndGet()
                                BypassVpnService.log(
                                    "✓ [${verified.size}] ${tested.pingMs} мс$sp | ${node.name.take(20)} | ${tested.capabilitiesTag()}"
                                )
                                notifyProgress("Найдено: ${verified.size}")
                            } else if (slowFallback.size < 5) {
                                slowFallback.add(tested)
                                BypassVpnService.log(
                                    "~ (медленный) ${tested.pingMs} мс$sp | ${node.name.take(20)}"
                                )
                            }
                        }
                    }
                }
                deepTasks.forEach {
                    try { it.get() } catch (_: Exception) {}
                }
            } finally {
                deepPool.shutdownNow()
            }
        } catch (e: Exception) {
            firstDiagErr.compareAndSet(null, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            stopProcessQuietly(proc)
            try { testConfigFile.delete() } catch (_: Exception) {}
        }
    }

    private fun probeTargetServices(node: VlessNode, socksPort: Int, pingMs: Long): TestedNode? {
        var ytOk = false
        if (!cancelFlag.get()) {
            val (ytResp, _) = socks5hHttpsGet(socksPort, "www.youtube.com", "/generate_204", 1800, maxBodyBytes = 0)
            ytOk = ytResp != null && (
                ytResp.code == 204 ||
                    (ytResp.code in 200..399 && !ytResp.location.lowercase().contains("/sorry"))
                )
        }

        var metaOk = false
        if (!cancelFlag.get()) {
            val (metaResp, _) = socks5hHttpsGet(socksPort, "www.instagram.com", "/", 1800, maxBodyBytes = 0)
            metaOk = metaResp != null && metaResp.code in 200..399
        }

        var tgOk = false
        if (!cancelFlag.get()) {
            val (tgResp, _) = socks5hHttpsGet(socksPort, "api.telegram.org", "/", 1600, maxBodyBytes = 0)
            tgOk = tgResp != null && tgResp.code in 200..404
        }

        if (!ytOk && !metaOk && !tgOk) return null

        var speedKbps = 0L
        if (!cancelFlag.get()) {
            val t0 = System.currentTimeMillis()
            val (spResp, _) = socks5hHttpsGet(socksPort, "speed.cloudflare.com", "/__down?bytes=65536", 2400, maxBodyBytes = 65536)
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            if (spResp != null && spResp.code == 200 && spResp.bytesRead > 4096) {
                speedKbps = (spResp.bytesRead * 8L) / dt
            }
        }

        return TestedNode(
            node = node,
            pingMs = pingMs,
            speedKbps = speedKbps,
            ytOk = ytOk,
            metaOk = metaOk,
            tgOk = tgOk
        )
    }

    private fun stopProcessQuietly(proc: Process?) {
        if (proc == null) return
        try { proc.destroy() } catch (_: Exception) {}
        try {
            if (!proc.waitFor(150, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                proc.waitFor(150, TimeUnit.MILLISECONDS)
            }
        } catch (_: Exception) {
            try { proc.destroyForcibly() } catch (_: Exception) {}
        }
    }

    private data class SimpleHttpResponse(
        val code: Int,
        val location: String,
        val bytesRead: Int
    )

    private fun socks5hHttpsGet(
        socksPort: Int,
        host: String,
        path: String,
        timeoutMs: Int,
        maxBodyBytes: Int
    ): Pair<SimpleHttpResponse?, String?> {
        val domainBytes = host.toByteArray(Charsets.UTF_8)
        if (domainBytes.size > 255) return Pair(null, "host too long")

        var rawSocket: Socket? = null
        var sslSocket: SSLSocket? = null
        return try {
            rawSocket = Socket()
            rawSocket.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
            rawSocket.soTimeout = timeoutMs

            val rawOut = rawSocket.getOutputStream()
            val rawIn = rawSocket.getInputStream()

            rawOut.write(byteArrayOf(0x05, 0x01, 0x00))
            rawOut.flush()
            val greet = readExact(rawIn, 2) ?: return Pair(null, "socks greet eof")
            if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) {
                return Pair(null, "socks greet failed")
            }

            val req = ByteArray(7 + domainBytes.size)
            req[0] = 0x05
            req[1] = 0x01
            req[2] = 0x00
            req[3] = 0x03
            req[4] = domainBytes.size.toByte()
            System.arraycopy(domainBytes, 0, req, 5, domainBytes.size)
            req[5 + domainBytes.size] = (443 shr 8).toByte()
            req[6 + domainBytes.size] = (443 and 0xFF).toByte()
            rawOut.write(req)
            rawOut.flush()

            val head = readExact(rawIn, 4) ?: return Pair(null, "socks reply eof")
            if (head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) {
                return Pair(null, "socks reply code=${head[1]}")
            }
            when (head[3].toInt() and 0xFF) {
                0x01 -> if (readExact(rawIn, 6) == null) return Pair(null, "socks addr4 eof")
                0x03 -> {
                    val lenBuf = readExact(rawIn, 1) ?: return Pair(null, "socks domlen eof")
                    val dLen = lenBuf[0].toInt() and 0xFF
                    if (readExact(rawIn, dLen + 2) == null) return Pair(null, "socks dom eof")
                }
                0x04 -> if (readExact(rawIn, 18) == null) return Pair(null, "socks addr6 eof")
                else -> return Pair(null, "socks bad atyp")
            }

            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            sslSocket = factory.createSocket(rawSocket, host, 443, true) as SSLSocket
            sslSocket.soTimeout = timeoutMs
            sslSocket.startHandshake()

            val httpReq = "GET $path HTTP/1.1\r\n" +
                "Host: $host\r\n" +
                "User-Agent: Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36\r\n" +
                "Connection: close\r\n\r\n"
            val sslOut = sslSocket.getOutputStream()
            sslOut.write(httpReq.toByteArray(Charsets.UTF_8))
            sslOut.flush()

            val sslIn = sslSocket.getInputStream()
            val headerBytes = ByteArrayOutputStream()
            var prev3 = 0
            var prev2 = 0
            var prev1 = 0
            while (headerBytes.size() < 16384) {
                val b = sslIn.read()
                if (b == -1) break
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }

            val headerText = headerBytes.toString("ISO-8859-1")
            val headerLines = headerText.split("\r\n")
            val statusLine = headerLines.firstOrNull().orEmpty()
            val statusParts = statusLine.split(' ')
            if (statusParts.size < 2) return Pair(null, "empty http status")
            val statusCode = statusParts[1].toIntOrNull() ?: return Pair(null, "bad http status")

            var location = ""
            var contentLength = -1
            for (i in 1 until headerLines.size) {
                val line = headerLines[i]
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    if (key == "location") location = value
                    if (key == "content-length") contentLength = value.toIntOrNull() ?: -1
                }
            }

            var totalBytes = 0
            if (maxBodyBytes > 0 && statusCode != 204 && statusCode !in 300..399) {
                val limit = if (contentLength in 0..maxBodyBytes) contentLength else maxBodyBytes
                val chunk = ByteArray(4096)
                try {
                    while (totalBytes < limit) {
                        val toRead = minOf(chunk.size, limit - totalBytes)
                        val n = sslIn.read(chunk, 0, toRead)
                        if (n <= 0) break
                        totalBytes += n
                    }
                } catch (_: SocketTimeoutException) {
                }
            }

            Pair(SimpleHttpResponse(statusCode, location, totalBytes), null)
        } catch (e: Exception) {
            Pair(null, "${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try { sslSocket?.close() } catch (_: Exception) {}
            try { rawSocket?.close() } catch (_: Exception) {}
        }
    }

    private fun readExact(input: InputStream, count: Int): ByteArray? {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n <= 0) return null
            offset += n
        }
        return buf
    }

    fun tcpPing(host: String, port: Int, timeoutMs: Int): Long {
        return try {
            val addr = InetAddress.getByName(host)
            val start = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(addr, port), timeoutMs)
            }
            System.currentTimeMillis() - start
        } catch (_: Exception) {
            -1L
        }
    }

    private fun downloadText(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 12000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "MyBypassXray/5.1")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun notifyProgress(msg: String) {
        onProgressListener?.invoke(msg)
    }
}
