package com.syncit.proxy

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class TelnetApiServer(private val manager: IPChangerManager) {

    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val pool = Executors.newCachedThreadPool()

    private val helpText =
        "SyncIT Proxy Android API Commands:\r\n" +
            "  help                 | print usage\r\n" +
            "  tor start            | start tor server\r\n" +
            "  tor stop             | stop tor server\r\n" +
            "  change start         | start auto ip changer\r\n" +
            "  change stop          | stop auto ip changer\r\n" +
            "  change now           | rotate ip immediately\r\n" +
            "  interval N           | set interval to N seconds\r\n" +
            "  blacklist N          | set blacklist TTL to N seconds\r\n" +
            "  uniqueip port N      | toggle unique ip for proxy port N\r\n" +
            "  country CODE         | set country (e.g. US, DE, ANY)\r\n" +
            "  status               | show current status & IPs\r\n" +
            "  proxies              | list active SOCKS5 proxy endpoints\r\n" +
            "  quit                 | close connection"

    fun start() {
        val host = if (manager.settings.isApiPublic()) "0.0.0.0" else "127.0.0.1"
        val port = manager.settings.getApiPort()
        try {
            serverSocket = ServerSocket(port, 16, InetAddress.getByName(host))
            running = true
            manager.log("API server bound to $host:$port OK.")
            pool.execute { acceptLoop() }
        } catch (e: Exception) {
            manager.log("API bind failed on $host:$port: ${e.message}", "ERROR")
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
    }

    private fun acceptLoop() {
        while (running) {
            val s = try {
                serverSocket?.accept()
            } catch (_: Exception) {
                break
            } ?: break
            pool.execute { handleClient(s) }
        }
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            try {
                val out = s.getOutputStream()
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                out.write("SyncIT Proxy Android API ${IPChangerManager.APP_VERSION}. Type 'help'.\r\n> ".toByteArray())
                out.flush()
                var line: String?
                while (running && reader.readLine().also { line = it } != null) {
                    val cmd = line!!.trim()
                    if (cmd.isEmpty()) {
                        out.write("> ".toByteArray())
                        out.flush()
                        continue
                    }
                    val (reply, close) = dispatch(cmd)
                    out.write((reply + "\r\n").toByteArray(Charsets.UTF_8))
                    if (close) return
                    out.write("> ".toByteArray())
                    out.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun dispatch(raw: String): Pair<String, Boolean> {
        val parts = raw.split(Regex("\\s+"))
        val low = parts.map { it.lowercase() }
        return when {
            low[0] == "quit" || low[0] == "exit" -> "Bye." to true
            low[0] == "help" -> helpText to false
            low == listOf("tor", "start") -> manager.startTor().second to false
            low == listOf("tor", "stop") -> manager.stopTor().second to false
            low == listOf("change", "start") || low == listOf("start") -> manager.startChanger().second to false
            low == listOf("change", "stop") || low == listOf("stop") -> manager.stopChanger().second to false
            low == listOf("change", "now") || low == listOf("newip") -> {
                pool.execute { manager.rotateAllNow(null) }
                "Triggered IP rotation." to false
            }
            low.size == 2 && low[0] == "interval" -> {
                val sec = low[1].toIntOrNull() ?: return "Usage: interval <seconds>" to false
                manager.settings.updateFromJson(JSONObject().put("interval", sec))
                "Interval set to ${manager.settings.getInterval()}s" to false
            }
            low.size == 2 && low[0] == "blacklist" -> {
                val sec = low[1].toIntOrNull() ?: return "Usage: blacklist <seconds>" to false
                manager.settings.updateFromJson(JSONObject().put("blacklist_seconds", sec))
                "Blacklist TTL set to ${manager.settings.getBlacklistSeconds()}s" to false
            }
            low.size == 3 && low[0] == "uniqueip" && low[1] == "port" -> {
                val port = low[2].toIntOrNull() ?: return "Usage: uniqueip port <port>" to false
                manager.toggleUniqueByPort(port).second to false
            }
            low.size >= 2 && low[0] == "country" -> {
                val code = parts.drop(1).joinToString(" ").uppercase()
                manager.settings.updateFromJson(JSONObject().put("country", code))
                "Country set to $code. Restart Tor server to apply." to false
            }
            low[0] == "proxies" -> {
                if (manager.instances.isEmpty()) "No active proxies." to false
                else manager.instances.joinToString("\r\n") { "127.0.0.1:${it.socksPort} -> ${it.currentIp}" } to false
            }
            low[0] == "status" -> {
                val lines = mutableListOf(
                    "Tor: ${if (manager.torRunning) "RUNNING" else "STOPPED"}",
                    "Changer: ${if (manager.changerRunning) "RUNNING" else "STOPPED"}",
                    "ExitNodes: ${manager.exitNodeCount} | Country: ${manager.settings.getCountry()}"
                )
                for (inst in manager.instances) {
                    lines.add("  :${inst.socksPort} [${inst.status}] IP=${inst.currentIp} unique=${inst.uniqueIp}")
                }
                lines.joinToString("\r\n") to false
            }
            else -> "Unknown command. Type 'help'." to false
        }
    }
}
