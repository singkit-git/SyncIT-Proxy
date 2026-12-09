package com.syncit.proxy

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object Socks5HttpClient {

    private fun readExact(ins: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = ins.read(buf, off, n - off)
            if (r < 0) throw EOFException("Unexpected EOF on SOCKS5 stream")
            off += r
        }
        return buf
    }

    private fun decodeChunked(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var idx = 0
        while (idx < body.size) {
            var crlf = -1
            for (i in idx until body.size - 1) {
                if (body[i] == '\r'.code.toByte() && body[i + 1] == '\n'.code.toByte()) {
                    crlf = i
                    break
                }
            }
            if (crlf == -1) break
            val sizeStr = String(body, idx, crlf - idx, Charsets.ISO_8859_1)
                .substringBefore(';').trim()
            if (sizeStr.isEmpty()) break
            val chunkSize = sizeStr.toIntOrNull(16) ?: break
            idx = crlf + 2
            if (chunkSize == 0) break
            val copyLen = minOf(chunkSize, body.size - idx)
            if (copyLen > 0) out.write(body, idx, copyLen)
            idx += chunkSize + 2
        }
        return out.toByteArray()
    }

    fun get(urlStr: String, proxyHost: String, proxyPort: Int, timeoutMs: Int = 15000): String {
        val uri = URI(urlStr)
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("Missing scheme")
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("Unsupported scheme: $scheme")
        }
        val host = uri.host ?: throw IllegalArgumentException("Missing host in $urlStr")
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        val path = buildString {
            append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
            if (!uri.rawQuery.isNullOrEmpty()) {
                append('?')
                append(uri.rawQuery)
            }
        }

        val rawSocket = Socket()
        try {
            rawSocket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            rawSocket.soTimeout = timeoutMs

            val out = rawSocket.getOutputStream()
            val ins = rawSocket.getInputStream()

            // SOCKS5 greeting: ver=5, nmethods=1, no-auth=0
            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            val greet = readExact(ins, 2)
            if (greet[0] != 5.toByte() || greet[1] != 0.toByte()) {
                throw IllegalStateException("SOCKS5 auth negotiation failed")
            }

            // SOCKS5 CONNECT with ATYP=0x03 (remote DNS via Tor)
            val hostBytes = host.toByteArray(Charsets.UTF_8)
            val req = ByteArrayOutputStream().apply {
                write(byteArrayOf(5, 1, 0, 3, hostBytes.size.toByte()))
                write(hostBytes)
                write((port ushr 8) and 0xFF)
                write(port and 0xFF)
            }.toByteArray()
            out.write(req)
            out.flush()

            val hdr = readExact(ins, 4)
            if (hdr[0] != 5.toByte() || hdr[1] != 0.toByte()) {
                throw IllegalStateException("SOCKS5 connect failed, code=${hdr[1].toInt() and 0xFF}")
            }
            when (hdr[3].toInt() and 0xFF) {
                1 -> readExact(ins, 6)
                3 -> {
                    val len = readExact(ins, 1)[0].toInt() and 0xFF
                    readExact(ins, len + 2)
                }
                4 -> readExact(ins, 18)
                else -> throw IllegalStateException("Unknown SOCKS5 ATYP")
            }

            val conn: Socket = if (scheme == "https") {
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val sslSock = sslFactory.createSocket(rawSocket, host, port, true) as SSLSocket
                sslSock.soTimeout = timeoutMs
                sslSock.startHandshake()
                sslSock
            } else {
                rawSocket
            }

            val httpReq = (
                "GET $path HTTP/1.1\r\n" +
                    "Host: $host\r\n" +
                    "User-Agent: SyncITProxyAndroid/1.3.0\r\n" +
                    "Accept: text/plain, */*\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)

            conn.getOutputStream().write(httpReq)
            conn.getOutputStream().flush()

            val respOut = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val cIn = conn.getInputStream()
            while (true) {
                val n = try {
                    cIn.read(buf)
                } catch (_: Exception) {
                    -1
                }
                if (n <= 0) break
                respOut.write(buf, 0, n)
            }
            val raw = respOut.toByteArray()

            // Split headers and body at 


            var sep = -1
            for (i in 0 until raw.size - 3) {
                if (raw[i] == 13.toByte() && raw[i + 1] == 10.toByte() &&
                    raw[i + 2] == 13.toByte() && raw[i + 3] == 10.toByte()
                ) {
                    sep = i
                    break
                }
            }
            if (sep == -1) throw IllegalStateException("Malformed HTTP response")
            val headers = String(raw, 0, sep, Charsets.ISO_8859_1)
            val statusLine = headers.lineSequence().firstOrNull().orEmpty()
            if (!statusLine.contains(" 200")) {
                throw IllegalStateException("HTTP error: $statusLine")
            }
            var body = raw.copyOfRange(sep + 4, raw.size)
            if (headers.lowercase().contains("transfer-encoding: chunked")) {
                body = decodeChunked(body)
            }
            return String(body, Charsets.UTF_8).trim()
        } finally {
            try {
                rawSocket.close()
            } catch (_: Exception) {
            }
        }
    }
}
