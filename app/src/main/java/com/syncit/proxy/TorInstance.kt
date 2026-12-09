package com.syncit.proxy

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

class TorInstance(
    val index: Int,
    val socksPort: Int,
    val controlPort: Int,
    @Volatile var uniqueIp: Boolean,
    dataRoot: File
) {
    val dataDir = File(dataRoot, "tordata$index")
    val torrcFile = File(dataDir, "torrc")
    val cookieFile = File(dataDir, "control_auth_cookie")
    val ipFile = File(dataDir, "ip.txt")
    val blacklist = BlacklistDb(File(dataDir, "blacklist.db"))

    @Volatile var process: Process? = null
    @Volatile var bootstrap: Int = 0
    @Volatile var status: String = "stopped"
    @Volatile var currentIp: String = "-"
    @Volatile var lastChangedSec: Long = 0L
    @Volatile var depleted: Boolean = false

    fun writeTorrc(
        proxyBind: String,
        country: String,
        strictNodes: Boolean,
        useBridges: Boolean,
        bridgeLines: List<String>
    ) {
        dataDir.mkdirs()
        val lines = mutableListOf(
            "SocksPort $proxyBind:$socksPort",
            "ControlPort 127.0.0.1:$controlPort",
            "CookieAuthentication 1",
            "CookieAuthFile ${cookieFile.absolutePath}",
            "DataDirectory ${dataDir.absolutePath}",
            "Log notice stdout",
            "AvoidDiskWrites 1"
        )

        val cleaned = country.trim().uppercase()
        if (cleaned.isNotEmpty() && cleaned != "ANY") {
            val codes = cleaned.split(Regex("[,;\\s]+"))
                .map { it.trim().lowercase().removePrefix("{").removeSuffix("}") }
                .filter { it.matches(Regex("[a-z]{2}")) }
                .map { "{$it}" }
            if (codes.isNotEmpty()) {
                lines.add("ExitNodes ${codes.joinToString(",")}")
                lines.add("StrictNodes ${if (strictNodes) 1 else 0}")
            }
        }

        if (useBridges && bridgeLines.isNotEmpty()) {
            val validBridges = bridgeLines.map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
            if (validBridges.isNotEmpty()) {
                lines.add("UseBridges 1")
                for (bl in validBridges) {
                    if (bl.lowercase().startsWith("bridge ")) {
                        lines.add(bl)
                    } else {
                        lines.add("Bridge $bl")
                    }
                }
            }
        }

        torrcFile.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
    }

    fun saveIpFile(ip: String) {
        try {
            ipFile.writeText(ip, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun sendControlCommand(command: String, timeoutMs: Int = 5000): Pair<Boolean, String> {
        if (!cookieFile.exists()) return false to "Control auth cookie missing"
        return try {
            val cookieHex = cookieFile.readBytes().joinToString("") { "%02x".format(it) }
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", controlPort), timeoutMs)
                sock.soTimeout = timeoutMs
                val out = sock.getOutputStream()
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                out.write("AUTHENTICATE $cookieHex\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val authResp = reader.readLine().orEmpty().trim()
                if (!authResp.startsWith("250")) {
                    return false to "Auth failed: $authResp"
                }
                out.write("$command\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                val cmdResp = reader.readLine().orEmpty().trim()
                cmdResp.startsWith("250") to cmdResp
            }
        } catch (e: Exception) {
            false to (e.message ?: "ControlPort error")
        }
    }

    fun signalNewnym(): Pair<Boolean, String> = sendControlCommand("SIGNAL NEWNYM")

    fun stop() {
        val p = process
        process = null
        if (p != null) {
            try {
                p.destroy()
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)
                    if (p.isAlive) p.destroyForcibly()
                }
            } catch (_: Exception) {
            }
        }
        bootstrap = 0
        status = "stopped"
        depleted = false
    }
}
