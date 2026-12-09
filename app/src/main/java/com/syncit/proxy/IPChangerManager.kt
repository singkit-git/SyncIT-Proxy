package com.syncit.proxy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class IPChangerManager(private val context: Context) {

    companion object {
        const val APP_VERSION = "1.3.0-apk"
        private val BOOTSTRAP_REGEX = Regex("Bootstrapped\\s+(\\d+)%")
        private val IPV4_REGEX = Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")
        private val IPV6_REGEX = Regex("^[0-9a-fA-F:]+$")

        val COMMON_COUNTRIES = listOf(
            "ANY" to "Any Country (Random)",
            "US" to "United States",
            "GB" to "United Kingdom",
            "DE" to "Germany",
            "NL" to "Netherlands",
            "FR" to "France",
            "CH" to "Switzerland",
            "SE" to "Sweden",
            "CA" to "Canada",
            "SG" to "Singapore",
            "JP" to "Japan",
            "AU" to "Australia",
            "FI" to "Finland",
            "NO" to "Norway",
            "PL" to "Poland",
            "RO" to "Romania",
            "LU" to "Luxembourg",
            "AT" to "Austria",
            "CZ" to "Czechia",
            "ES" to "Spain",
            "IT" to "Italy",
            "BR" to "Brazil",
            "IN" to "India",
            "PH" to "Philippines"
        )
    }

    val settings = AppSettings(context)
    val dataRoot = File(context.filesDir, "Data").apply { mkdirs() }
    val bridgesFile = File(context.filesDir, "bridges.txt")
    val proxyListFile = File(context.filesDir, "proxylist.txt")

    val instances = CopyOnWriteArrayList<TorInstance>()

    @Volatile var torRunning: Boolean = false
    @Volatile var changerRunning: Boolean = false
    @Volatile var nextChangeAtMs: Long = 0L
    @Volatile var exitNodeCount: Int = 0
    @Volatile var onStatusChanged: (() -> Unit)? = null

    private val lock = Any()
    private val logBuffer = ArrayDeque<JSONObject>(400)
    private var lastLogMsg = ""
    private var lastLogMs = 0L
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private var changerThread: Thread? = null
    @Volatile private var stopChangerFlag = false
    @Volatile private var rotateNowFlag = false
    private val workerPool = Executors.newCachedThreadPool()

    init {
        if (!bridgesFile.exists()) {
            bridgesFile.writeText(
                "# Paste Tor bridge lines below (one per line)\n" +
                    "# Standard relay/vanilla bridges work directly in APK.\n",
                Charsets.UTF_8
            )
        }
    }

    fun log(msg: String, level: String = "INFO", dedupeMs: Long = 15000L) {
        if (level == "DEBUG" && !settings.isDebug()) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (msg == lastLogMsg && (now - lastLogMs) < dedupeMs) return
            lastLogMsg = msg
            lastLogMs = now
            if (logBuffer.size >= 400) logBuffer.removeFirst()
            logBuffer.addLast(JSONObject().apply {
                put("ts", timeFmt.format(Date(now)))
                put("level", level)
                put("msg", msg)
            })
        }
    }

    fun clearLogs() {
        synchronized(lock) { logBuffer.clear() }
    }

    fun getBridgesText(): String =
        if (bridgesFile.exists()) bridgesFile.readText(Charsets.UTF_8) else ""

    fun saveBridgesText(text: String) {
        bridgesFile.writeText(text, Charsets.UTF_8)
    }

    private fun findTorBinary(): File? {
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val libTor = File(nativeDir, "libtor.so")
        return if (libTor.exists()) libTor else null
    }

    private fun countExitNodes(): Int {
        val consensus = File(dataRoot, "tordata0/cached-microdesc-consensus")
        if (!consensus.exists()) return exitNodeCount
        var count = 0
        try {
            consensus.forEachLine { line ->
                if (line.startsWith("s ") && line.contains(" Exit") && line.contains(" Running")) {
                    count++
                }
            }
        } catch (_: Exception) {
        }
        if (count > 0) exitNodeCount = count
        return exitNodeCount
    }

    private fun isValidIp(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.length > 45) return false
        return IPV4_REGEX.matches(t) || (t.contains(":") && IPV6_REGEX.matches(t))
    }

    fun startTor(): Pair<Boolean, String> {
        synchronized(lock) {
            if (torRunning) return false to "Tor server is already running."
            val torBin = findTorBinary()
                ?: return (false to "libtor.so not found in nativeLibraryDir.").also {
                    log(it.second, "ERROR")
                }

            val count = settings.getMultiCount()
            val socksBase = settings.getSocksBasePort()
            val ctrlBase = settings.getControlBasePort()
            val proxyBind = if (settings.isProxyPublic()) "0.0.0.0" else "127.0.0.1"
            val country = settings.getCountry()
            val strictNodes = settings.isStrictNodes()
            val useBridges = settings.isUseBridges()
            val uniqueDefault = settings.isUniqueIp()
            val sessionOnly = settings.isBlacklistSessionOnly()
            val bridges = getBridgesText().lines()

            instances.clear()
            val proxyExport = mutableListOf<String>()

            for (i in 0 until count) {
                val sPort = socksBase + i
                val cPort = ctrlBase + i
                val inst = TorInstance(i, sPort, cPort, uniqueDefault, dataRoot)
                if (sessionOnly) inst.blacklist.clear()
                inst.writeTorrc(proxyBind, country, strictNodes, useBridges, bridges)
                instances.add(inst)
                proxyExport.add("socks5://127.0.0.1:$sPort")
            }

            try {
                proxyListFile.writeText(proxyExport.joinToString("\n") + "\n", Charsets.UTF_8)
            } catch (_: Exception) {
            }

            val modeLabel = if (useBridges) "bridges" else "direct connection"
            log("Starting $count Tor instance(s) using $modeLabel (country=$country).")

            for (inst in instances) {
                try {
                    inst.status = "starting"
                    val pb = ProcessBuilder(torBin.absolutePath, "-f", inst.torrcFile.absolutePath)
                    pb.directory(inst.dataDir)
                    pb.redirectErrorStream(true)
                    pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                    inst.process = pb.start()
                    workerPool.execute { watchTorOutput(inst) }
                } catch (e: Exception) {
                    inst.status = "error"
                    log("Proxy :${inst.socksPort} failed to start: ${e.message}", "ERROR")
                }
            }

            torRunning = true
            onStatusChanged?.invoke()
            return true to "Started $count Tor instance(s)."
        }
    }

    private fun watchTorOutput(inst: TorInstance) {
        val proc = inst.process ?: return
        try {
            BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) {
                    val l = line!!.trim()
                    if (l.isEmpty()) continue
                    val m = BOOTSTRAP_REGEX.find(l)
                    if (m != null) {
                        val pct = m.groupValues[1].toIntOrNull() ?: 0
                        inst.bootstrap = pct
                        if (pct >= 100) {
                            inst.status = "ready"
                            log("Proxy 127.0.0.1:${inst.socksPort} bootstrapped 100% (READY).")
                            countExitNodes()
                            workerPool.execute {
                                resolveInstanceIp(inst, recordBlacklist = false)
                                onStatusChanged?.invoke()
                            }
                        } else {
                            inst.status = "bootstrapping $pct%"
                        }
                        onStatusChanged?.invoke()
                    } else if (l.contains("[err]", ignoreCase = true) || l.contains("[warn]", ignoreCase = true)) {
                        log("[Tor:${inst.socksPort}] $l", "DEBUG")
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (torRunning && inst.status != "stopped") {
            inst.status = "exited"
            log("Tor instance :${inst.socksPort} exited unexpectedly.", "WARN")
            onStatusChanged?.invoke()
        }
    }

    fun stopTor(): Pair<Boolean, String> {
        stopChanger()
        synchronized(lock) {
            if (!torRunning && instances.isEmpty()) return false to "Tor server is not running."
            val sessionOnly = settings.isBlacklistSessionOnly()
            for (inst in instances) {
                inst.stop()
                if (sessionOnly) inst.blacklist.clear()
            }
            torRunning = false
            log("Tor server stopped.")
            onStatusChanged?.invoke()
            return true to "Tor server stopped."
        }
    }

    private fun activeIpsExcept(excludeIndex: Int): Set<String> =
        instances.filter { it.index != excludeIndex && it.currentIp !in listOf("", "-", "ERROR") }
            .map { it.currentIp }
            .toSet()

    private fun fetchIpThroughProxy(socksPort: Int): String? {
        val urls = settings.getIpCheckUrls()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf("https://checkip.amazonaws.com/", "https://api.ipify.org/") }
        for (url in urls) {
            try {
                val body = Socks5HttpClient.get(url, "127.0.0.1", socksPort, 14000)
                val firstLine = body.lineSequence().firstOrNull()?.trim().orEmpty()
                if (isValidIp(firstLine)) return firstLine
            } catch (e: Exception) {
                log("IP check $url via :$socksPort failed: ${e.message}", "DEBUG")
            }
        }
        return null
    }

    fun resolveInstanceIp(inst: TorInstance, recordBlacklist: Boolean = true): String? {
        if (inst.bootstrap < 100) return null
        val ip = fetchIpThroughProxy(inst.socksPort) ?: return null
        inst.currentIp = ip
        inst.lastChangedSec = System.currentTimeMillis() / 1000L
        inst.saveIpFile(ip)
        if (recordBlacklist) inst.blacklist.add(ip)
        return ip
    }

    fun rotateInstance(inst: TorInstance): Pair<Boolean, String> {
        if (inst.bootstrap < 100) {
            return false to "Proxy :${inst.socksPort} not bootstrapped yet (${inst.bootstrap}%)."
        }
        val ttl = settings.getBlacklistSeconds()
        val maxRetries = settings.getMaxRetries()
        val oldIp = inst.currentIp

        for (attempt in 1..maxRetries) {
            val (ok, resp) = inst.signalNewnym()
            if (!ok) {
                log("NEWNYM failed on :${inst.socksPort}: $resp", "WARN")
                return false to resp
            }
            try {
                Thread.sleep(1500)
            } catch (_: InterruptedException) {
                return false to "Interrupted"
            }

            val newIp = fetchIpThroughProxy(inst.socksPort)
            if (newIp == null) {
                log("Proxy :${inst.socksPort} IP resolve failed ($attempt/$maxRetries).", "WARN")
                continue
            }

            if (!inst.uniqueIp) {
                inst.currentIp = newIp
                inst.lastChangedSec = System.currentTimeMillis() / 1000L
                inst.depleted = false
                inst.saveIpFile(newIp)
                inst.blacklist.add(newIp)
                log("Proxy :${inst.socksPort} IP -> $newIp")
                onStatusChanged?.invoke()
                return true to newIp
            }

            val otherIps = activeIpsExcept(inst.index)
            if (!inst.blacklist.isBlacklisted(newIp, ttl) && newIp !in otherIps) {
                inst.currentIp = newIp
                inst.lastChangedSec = System.currentTimeMillis() / 1000L
                inst.depleted = false
                inst.saveIpFile(newIp)
                inst.blacklist.add(newIp)
                log("Proxy :${inst.socksPort} unique IP -> $newIp")
                onStatusChanged?.invoke()
                return true to newIp
            }

            log("Proxy :${inst.socksPort} duplicate/blacklisted IP $newIp ($attempt/$maxRetries)", "DEBUG")
            if (attempt < maxRetries) {
                try {
                    Thread.sleep(3000)
                } catch (_: InterruptedException) {
                    return false to "Interrupted"
                }
            }
        }

        inst.depleted = true
        log(
            "Proxy :${inst.socksPort} IP pool depleted or unchanged ($oldIp); postponing until next cycle.",
            "WARN",
            dedupeMs = 30000L
        )
        onStatusChanged?.invoke()
        return false to "IP pool depleted; postponed."
    }

    fun rotateAllNow(targetIndex: Int? = null) {
        if (!torRunning) return
        val targets = if (targetIndex != null) {
            instances.filter { it.index == targetIndex }
        } else {
            instances.toList()
        }
        val latch = CountDownLatch(targets.size)
        for (inst in targets) {
            workerPool.execute {
                try {
                    rotateInstance(inst)
                } finally {
                    latch.countDown()
                }
            }
        }
        try {
            latch.await(90, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        countExitNodes()
        onStatusChanged?.invoke()
    }

    fun startChanger(): Pair<Boolean, String> {
        synchronized(lock) {
            if (!torRunning) return false to "Start Tor server first."
            if (changerRunning) return false to "IP Changer is already running."
            changerRunning = true
            stopChangerFlag = false
            rotateNowFlag = false
            changerThread = Thread({ changerLoop() }, "SyncITProxyLoop").apply {
                isDaemon = true
                start()
            }
            log("IP Changer started (interval=${settings.getInterval()}s).")
            onStatusChanged?.invoke()
            return true to "IP Changer started."
        }
    }

    fun stopChanger(): Pair<Boolean, String> {
        synchronized(lock) {
            if (!changerRunning) return false to "IP Changer is not running."
            changerRunning = false
            nextChangeAtMs = 0L
            stopChangerFlag = true
            changerThread?.interrupt()
            log("IP Changer stopped.")
            onStatusChanged?.invoke()
            return true to "IP Changer stopped."
        }
    }

    private fun changerLoop() {
        while (!stopChangerFlag) {
            val intervalMs = settings.getInterval() * 1000L
            nextChangeAtMs = System.currentTimeMillis() + intervalMs
            while (!stopChangerFlag) {
                if (rotateNowFlag) {
                    rotateNowFlag = false
                    break
                }
                val rem = nextChangeAtMs - System.currentTimeMillis()
                if (rem <= 0) break
                try {
                    Thread.sleep(minOf(500L, rem))
                } catch (_: InterruptedException) {
                    if (stopChangerFlag) return
                }
            }
            if (stopChangerFlag) break
            rotateAllNow(null)
        }
    }

    fun setInstanceUnique(index: Int, enabled: Boolean): Pair<Boolean, String> {
        val inst = instances.firstOrNull { it.index == index }
            ?: return false to "Proxy index not found"
        inst.uniqueIp = enabled
        log("Proxy :${inst.socksPort} Unique IP -> ${if (enabled) "ON" else "OFF"}")
        return true to "Updated"
    }

    fun toggleUniqueByPort(port: Int): Pair<Boolean, String> {
        val inst = instances.firstOrNull { it.socksPort == port }
            ?: return false to "No proxy running on port $port"
        inst.uniqueIp = !inst.uniqueIp
        val st = if (inst.uniqueIp) "ON" else "OFF"
        log("API: Proxy :$port Unique IP -> $st")
        return true to "uniqueip port $port = $st"
    }

    fun getNotificationSummary(): String {
        if (!torRunning) return "Idle • Tap to open"
        val first = instances.firstOrNull()
        val ip = first?.currentIp ?: "-"
        val port = first?.socksPort ?: settings.getSocksBasePort()
        return if (changerRunning) {
            val rem = ((nextChangeAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            "IP: $ip • SOCKS5 :$port • Next in ${rem}s"
        } else {
            "IP: $ip • SOCKS5 :$port • ${first?.status ?: "running"}"
        }
    }

    fun getStateJson(): JSONObject {
        val ttl = settings.getBlacklistSeconds()
        val instArr = JSONArray()
        for (inst in instances) {
            instArr.put(JSONObject().apply {
                put("index", inst.index)
                put("socks_port", inst.socksPort)
                put("control_port", inst.controlPort)
                put("status", inst.status)
                put("bootstrap", inst.bootstrap)
                put("ip", inst.currentIp)
                put("unique_ip", inst.uniqueIp)
                put("depleted", inst.depleted)
                put("blacklist_count", inst.blacklist.count(ttl))
                put("last_changed", inst.lastChangedSec)
            })
        }
        val countriesArr = JSONArray()
        for ((code, name) in COMMON_COUNTRIES) {
            countriesArr.put(JSONArray().apply {
                put(code)
                put(name)
            })
        }
        val logsArr = JSONArray()
        synchronized(lock) {
            for (entry in logBuffer) logsArr.put(entry)
        }
        val countdown = if (changerRunning && nextChangeAtMs > 0L) {
            ((nextChangeAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
        } else 0L

        return JSONObject().apply {
            put("version", APP_VERSION)
            put("tor_running", torRunning)
            put("changer_running", changerRunning)
            put("countdown", countdown)
            put("exit_nodes", exitNodeCount)
            put("instances", instArr)
            put("settings", settings.toJson())
            put("bridges", getBridgesText())
            put("countries", countriesArr)
            put("logs", logsArr)
        }
    }
}
