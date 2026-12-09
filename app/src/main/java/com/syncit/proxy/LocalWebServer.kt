package com.syncit.proxy

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

class LocalWebServer(
    private val context: Context,
    private val manager: IPChangerManager
) {
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val pool = Executors.newCachedThreadPool()
    private val htmlUiBytes: ByteArray by lazy {
        context.assets.open("index.html").use { it.readBytes() }
    }

    fun start() {
        val host = if (manager.settings.isWebPublic()) "0.0.0.0" else "127.0.0.1"
        val port = manager.settings.getWebPort()
        try {
            serverSocket = ServerSocket(port, 32, InetAddress.getByName(host))
            running = true
            manager.log("Local UI server listening at http://$host:$port")
            pool.execute { acceptLoop() }
        } catch (e: Exception) {
            manager.log("Web UI bind failed on $host:$port: ${e.message}", "ERROR")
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
            val sock = try {
                serverSocket?.accept()
            } catch (_: Exception) {
                break
            } ?: break
            pool.execute { handleHttp(sock) }
        }
    }

    private fun readLineCrLf(ins: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = ins.read()
            if (b == -1) return if (out.size() == 0) null else out.toString("ISO-8859-1")
            if (prev == 13 && b == 10) {
                val arr = out.toByteArray()
                return String(arr, 0, (arr.size - 1).coerceAtLeast(0), Charsets.ISO_8859_1)
            }
            out.write(b)
            prev = b
        }
    }

    private fun sendResponse(out: OutputStream, status: String, contentType: String, body: ByteArray) {
        val headers = (
            "HTTP/1.1 $status\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        out.write(headers)
        out.write(body)
        out.flush()
    }

    private fun sendJson(out: OutputStream, obj: JSONObject, status: String = "200 OK") {
        sendResponse(out, status, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun handleHttp(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 10000
                val ins = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()

                val requestLine = readLineCrLf(ins) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawTarget = parts[1]
                val path = rawTarget.substringBefore("?")
                val query = rawTarget.substringAfter("?", "")

                var contentLength = 0
                while (true) {
                    val h = readLineCrLf(ins) ?: break
                    if (h.isEmpty()) break
                    val idx = h.indexOf(':')
                    if (idx > 0 && h.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                        contentLength = h.substring(idx + 1).trim().toIntOrNull() ?: 0
                    }
                }

                val bodyBytes = if (contentLength > 0 && contentLength < 1024 * 1024) {
                    val buf = ByteArray(contentLength)
                    var off = 0
                    while (off < contentLength) {
                        val r = ins.read(buf, off, contentLength - off)
                        if (r <= 0) break
                        off += r
                    }
                    buf
                } else ByteArray(0)

                if (method == "GET") {
                    when (path) {
                        "/" -> sendResponse(out, "200 OK", "text/html; charset=utf-8", htmlUiBytes)
                        "/api/state" -> sendJson(out, manager.getStateJson())
                        "/api/blacklist" -> {
                            val idx = parseQueryParam(query, "index")?.toIntOrNull() ?: 0
                            val ttl = manager.settings.getBlacklistSeconds()
                            val inst = manager.instances.firstOrNull { it.index == idx }
                            val items = inst?.blacklist?.listAllJson(ttl) ?: org.json.JSONArray()
                            sendJson(out, JSONObject().put("items", items))
                        }
                        else -> sendJson(out, JSONObject().put("error", "Not found"), "404 Not Found")
                    }
                } else if (method == "POST") {
                    val data = if (bodyBytes.isNotEmpty()) {
                        JSONObject(String(bodyBytes, Charsets.UTF_8))
                    } else JSONObject()

                    when (path) {
                        "/api/tor/start" -> {
                            val (ok, msg) = manager.startTor()
                            sendJson(out, JSONObject().put("ok", ok).put("msg", msg))
                        }
                        "/api/tor/stop" -> {
                            val (ok, msg) = manager.stopTor()
                            sendJson(out, JSONObject().put("ok", ok).put("msg", msg))
                        }
                        "/api/changer/start" -> {
                            val (ok, msg) = manager.startChanger()
                            sendJson(out, JSONObject().put("ok", ok).put("msg", msg))
                        }
                        "/api/changer/stop" -> {
                            val (ok, msg) = manager.stopChanger()
                            sendJson(out, JSONObject().put("ok", ok).put("msg", msg))
                        }
                        "/api/changer/rotate" -> {
                            val idx = if (data.has("index") && !data.isNull("index")) data.optInt("index") else null
                            pool.execute { manager.rotateAllNow(idx) }
                            sendJson(out, JSONObject().put("ok", true).put("msg", "Rotation requested"))
                        }
                        "/api/instance/unique" -> {
                            val (ok, msg) = manager.setInstanceUnique(
                                data.optInt("index", 0),
                                data.optBoolean("enabled", false)
                            )
                            sendJson(out, JSONObject().put("ok", ok).put("msg", msg))
                        }
                        "/api/settings" -> {
                            val sObj = data.optJSONObject("settings")
                            if (sObj != null) manager.settings.updateFromJson(sObj)
                            if (data.has("bridges") && !data.isNull("bridges")) {
                                manager.saveBridgesText(data.optString("bridges", ""))
                            }
                            manager.log("Settings updated.")
                            sendJson(out, JSONObject().put("ok", true).put("msg", "Saved"))
                        }
                        "/api/blacklist/remove" -> {
                            val idx = data.optInt("index", 0)
                            val ip = data.optString("ip", "")
                            manager.instances.firstOrNull { it.index == idx }?.blacklist?.remove(ip)
                            sendJson(out, JSONObject().put("ok", true))
                        }
                        "/api/blacklist/clear" -> {
                            val idx = data.optInt("index", 0)
                            manager.instances.firstOrNull { it.index == idx }?.blacklist?.clear()
                            sendJson(out, JSONObject().put("ok", true))
                        }
                        "/api/logs/clear" -> {
                            manager.clearLogs()
                            sendJson(out, JSONObject().put("ok", true))
                        }
                        else -> sendJson(out, JSONObject().put("error", "Not found"), "404 Not Found")
                    }
                } else {
                    sendJson(out, JSONObject().put("error", "Method not allowed"), "405 Method Not Allowed")
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun parseQueryParam(query: String, key: String): String? {
        if (query.isEmpty()) return null
        for (pair in query.split("&")) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == key) {
                return URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            }
        }
        return null
    }
}
