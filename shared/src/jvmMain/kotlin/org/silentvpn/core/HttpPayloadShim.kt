package org.silentvpn.core

import kotlinx.serialization.Serializable
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback SOCKS5 server that injects a custom HTTP payload in front of the engine's traffic.
 *
 * No engine supports a custom HTTP payload natively, and the SSH-only [PayloadProxy] cannot be
 * reused (Xray/sing-box open their own sockets). So the engine dials this shim instead, and
 * the shim does the payload dance for every connection:
 *
 *  1. Accept a SOCKS5 CONNECT for the target server.
 *  2. Open TCP to the HTTP proxy ([Spec.proxyHost]:[Spec.proxyPort]) — directly, or through
 *     the SlowDNS tunnel's SOCKS port ([Spec.upstreamSocksPort]) when one is set — or to the
 *     target itself when [Spec.proxyHost] is blank (direct mode, like the SSH payload modes).
 *  3. Write the rendered payload ([PayloadText], placeholders [host] [port] [host_port]
 *     [method] [protocol] [crlf] [cr] [lf] [split] [split=N]).
 *  4. Consume the proxy's FULL HTTP reply — headers AND body. A GET payload usually returns
 *     a page; leftover body bytes would be spliced to the engine as if they were the start
 *     of the tunnel and corrupt it. A payload may contain several pipelined requests (GET
 *     then CONNECT); the number of replies is counted from the rendered payload
 *     (one reply per blank line), so no timing guess is involved.
 *  5. Reply SOCKS success and splice bytes both ways until either side closes.
 *
 * Reply rules: status >= 400 is a rejection (real error, never a fake success), and a reply
 * that says `Connection: close` is an error too — the connection would die before the tunnel
 * starts, so such a payload cannot work. Bodies are consumed by Content-Length or chunked
 * transfer-encoding; a reply with neither is treated as having no body (a close-delimited
 * body cannot be consumed without closing the tunnel).
 *
 * TCP only: SOCKS UDP ASSOCIATE is refused, and UDP-based protocols must not be pointed at
 * the shim (the planner guards those off). The shim binds one fixed loopback port
 * ([LocalPorts.PAYLOAD_SHIM][org.silentvpn.domain.config.LocalPorts.PAYLOAD_SHIM]) so a
 * re-plan (network change, geo reload) keeps pointing at the same running shim.
 */
class HttpPayloadShim(
    val spec: Spec,
    private val log: (String) -> Unit = {},
) {
    @Serializable
    data class Spec(
        /** Fixed loopback port the shim listens on. */
        val listenPort: Int,
        /** HTTP proxy to send the payload to; blank = direct mode (dial the target itself). */
        val proxyHost: String,
        val proxyPort: Int,
        /** Payload template, rendered per connection with the SOCKS target as [host]/[port]. */
        val payload: String,
        /** Default delay for a bare [split] in the template. */
        val delayMs: Int = 200,
        /** Optional upstream SOCKS5 port (SlowDNS tunnel) the proxy connection goes through. */
        val upstreamSocksPort: Int? = null,
        val upstreamSocksHost: String = "127.0.0.1",
    )

    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)
    private val live = Collections.synchronizedSet(HashSet<Socket>())

    @Volatile var lastError: String? = null

    val isRunning: Boolean get() = running.get() && server?.isBound == true

    fun start(): Int {
        lastError = null
        if (spec.payload.isBlank()) {
            lastError = "payload is empty"
            return -1
        }
        if (spec.listenPort !in 1..65535) {
            lastError = "invalid listen port ${spec.listenPort}"
            return -1
        }
        if (spec.proxyHost.trim().isNotEmpty() && spec.proxyPort !in 1..65535) {
            lastError = "invalid proxy port ${spec.proxyPort}"
            return -1
        }
        return try {
            val srv = ServerSocket()
            srv.reuseAddress = true
            srv.bind(InetSocketAddress("127.0.0.1", spec.listenPort))
            server = srv
            running.set(true)
            Thread({ acceptLoop(srv) }, "payload-shim-accept").apply { isDaemon = true }.start()
            log("listening on 127.0.0.1:${spec.listenPort}, proxy ${spec.proxyHost.ifBlank { "<direct>" }}:${spec.proxyPort}" +
                (spec.upstreamSocksPort?.let { " via SOCKS 127.0.0.1:$it" } ?: ""))
            spec.listenPort
        } catch (e: Exception) {
            lastError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            log("failed to start: $lastError")
            stop()
            -1
        }
    }

    fun stop() {
        running.set(false)
        runCatching { server?.close() }
        server = null
        synchronized(live) { live.toList() }.forEach { runCatching { it.close() } }
        live.clear()
    }

    private fun acceptLoop(listener: ServerSocket) {
        while (running.get()) {
            val client = try {
                listener.accept()
            } catch (e: Exception) {
                if (running.get()) continue else return
            }
            Thread({ serveClient(client) }, "payload-shim-client").apply { isDaemon = true }.start()
        }
    }

    private fun serveClient(client: Socket) {
        live += client
        var upstream: Socket? = null
        try {
            client.use { socket ->
                socket.tcpNoDelay = true
                val fromClient = socket.getInputStream()
                val toClient = socket.getOutputStream()
                val target = readConnectRequest(fromClient, toClient) ?: return
                upstream = try {
                    openUpstream(target)
                } catch (e: Exception) {
                    lastError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    log("upstream failed for ${target.host}:${target.port}: $lastError")
                    toClient.socksReply(REPLY_GENERAL_FAILURE)
                    return
                }
                live += upstream!!
                try {
                    sendPayloadAndConsumeReplies(upstream!!, target)
                } catch (e: Exception) {
                    lastError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                    log("payload rejected for ${target.host}:${target.port}: $lastError")
                    toClient.socksReply(REPLY_REFUSED)
                    return
                }
                upstream!!.soTimeout = 0
                toClient.socksReply(REPLY_SUCCEEDED)
                splice(fromClient, toClient, upstream!!)
            }
        } catch (e: Exception) {
            if (running.get()) log("client ended: ${e.message}")
        } finally {
            live -= client
            upstream?.let { live -= it; runCatching { it.close() } }
        }
    }

    private class Target(val host: String, val port: Int)

    private fun readConnectRequest(input: InputStream, output: OutputStream): Target? {
        if (input.read() != SOCKS_VERSION) return null
        val methodCount = input.read()
        if (methodCount < 0) return null
        input.readExactBytes(methodCount)
        output.sendAll(byteArrayOf(SOCKS_VERSION.toByte(), METHOD_NO_AUTH.toByte()))

        if (input.read() != SOCKS_VERSION) return null
        val command = input.read()
        input.read()
        val host = when (input.read()) {
            ADDR_IPV4 -> InetAddress.getByAddress(input.readExactBytes(4)).hostAddress
            ADDR_IPV6 -> InetAddress.getByAddress(input.readExactBytes(16)).hostAddress
            ADDR_DOMAIN -> {
                val length = input.read()
                if (length <= 0) return null
                String(input.readExactBytes(length), Charsets.US_ASCII)
            }
            else -> {
                output.socksReply(REPLY_ADDRESS_TYPE_UNSUPPORTED)
                return null
            }
        }
        val portBytes = input.readExactBytes(2)
        val port = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)
        if (command != CMD_CONNECT) {
            output.socksReply(REPLY_COMMAND_UNSUPPORTED)
            return null
        }
        return Target(host, port)
    }

    /**
     * Opens the transport socket to the proxy (or to the target in direct mode) and returns
     * it with a read timeout still armed for the payload handshake.
     */
    private fun openUpstream(target: Target): Socket {
        val dialHost = spec.proxyHost.trim().ifEmpty { target.host }
        val dialPort = if (spec.proxyHost.trim().isEmpty()) target.port else spec.proxyPort
        val upstreamPort = spec.upstreamSocksPort
        val socket = if (upstreamPort != null) {
            connectViaUpstreamSocks(dialHost, dialPort, upstreamPort)
        } else {
            Socket().apply {
                tcpNoDelay = true
                try {
                    connect(InetSocketAddress(dialHost, dialPort), CONNECT_TIMEOUT_MS)
                } catch (e: Exception) {
                    runCatching { close() }
                    throw e
                }
            }
        }
        socket.soTimeout = REPLY_TIMEOUT_MS
        return socket
    }

    /** SOCKS5 CONNECT through an upstream SOCKS server (the SlowDNS tunnel's SOCKS port). */
    private fun connectViaUpstreamSocks(host: String, port: Int, socksPort: Int): Socket {
        val socks = Socket()
        try {
            socks.tcpNoDelay = true
            socks.connect(InetSocketAddress(spec.upstreamSocksHost, socksPort), CONNECT_TIMEOUT_MS)
            socks.soTimeout = REPLY_TIMEOUT_MS
            val out = socks.getOutputStream()
            val input = socks.getInputStream()
            out.sendAll(byteArrayOf(SOCKS_VERSION.toByte(), 0x01, METHOD_NO_AUTH.toByte()))
            val greeting = input.readExactBytes(2)
            if (greeting[0] != SOCKS_VERSION.toByte() || greeting[1] != METHOD_NO_AUTH.toByte()) {
                throw IOException("upstream SOCKS5 refused no-auth (got ${greeting.joinToString(",")})")
            }
            val request = ByteArrayOutputStream().apply {
                write(SOCKS_VERSION); write(CMD_CONNECT); write(0)
                val ipBytes = ipLiteralBytes(host)
                when {
                    ipBytes != null && ipBytes.size == 4 -> { write(ADDR_IPV4); write(ipBytes) }
                    ipBytes != null && ipBytes.size == 16 -> { write(ADDR_IPV6); write(ipBytes) }
                    else -> {
                        val name = host.toByteArray(Charsets.UTF_8)
                        require(name.size in 1..255) { "upstream SOCKS hostname too long" }
                        write(ADDR_DOMAIN); write(name.size); write(name)
                    }
                }
                write((port shr 8) and 0xFF); write(port and 0xFF)
            }
            out.sendAll(request.toByteArray())
            val head = input.readExactBytes(4)
            if (head[0] != SOCKS_VERSION.toByte()) throw IOException("upstream SOCKS5 bad reply version")
            if (head[1] != REPLY_SUCCEEDED.toByte()) {
                throw IOException("upstream SOCKS5 CONNECT failed (reply ${head[1].toInt() and 0xFF})")
            }
            when (head[3].toInt() and 0xFF) {
                ADDR_IPV4 -> input.readExactBytes(4)
                ADDR_IPV6 -> input.readExactBytes(16)
                ADDR_DOMAIN -> {
                    val length = input.read()
                    if (length <= 0) throw IOException("upstream SOCKS5 bad domain length")
                    input.readExactBytes(length)
                }
                else -> throw IOException("upstream SOCKS5 bad address type ${head[3]}")
            }
            input.readExactBytes(2)
            return socks
        } catch (e: Exception) {
            runCatching { socks.close() }
            throw e
        }
    }

    private fun ipLiteralBytes(host: String): ByteArray? {
        if (!org.silentvpn.domain.config.XrayJsonBuilder.isIpLiteral(host)) return null
        return runCatching { InetAddress.getByName(host).address }.getOrNull()
    }

    /**
     * Writes the rendered payload to the proxy and consumes every HTTP reply it produces,
     * headers AND body. The number of replies is the number of requests in the rendered
     * payload (one blank line each). Nothing is left in the stream, so the bytes the engine
     * sends afterwards reach the proxy clean.
     */
    private fun sendPayloadAndConsumeReplies(upstream: Socket, target: Target) {
        val template = spec.payload
        val unknown = PayloadText.unknownTokens(template)
        if (unknown.isNotEmpty()) log("payload has unknown tags kept as plain text: ${unknown.joinToString { "[$it]" }}")
        val parts = PayloadText.render(template, target.host, target.port, spec.delayMs)
        val rendered = parts.fold(ByteArrayOutputStream()) { acc, part -> acc.apply { write(part.bytes) } }.toByteArray()
        val requests = rendered.countMatches(REQUEST_END)
        if (requests > MAX_HTTP_REPLIES) {
            throw IOException("payload has $requests requests; at most $MAX_HTTP_REPLIES are supported")
        }
        val out = upstream.getOutputStream()
        for ((index, part) in parts.withIndex()) {
            out.write(part.bytes)
            out.flush()
            if (part.delayAfterMs > 0 && index < parts.lastIndex) Thread.sleep(part.delayAfterMs.toLong())
        }
        log("payload sent to ${upstream.remoteSocketAddress}: ${parts.sumOf { it.bytes.size }} bytes, $requests request(s)")
        if (requests == 0) return
        val pushback = PushbackInputStream(upstream.getInputStream(), PEEK_BYTES)
        consumeHttpReplies(pushback, requests)
    }

    /**
     * Consumes exactly [expected] HTTP replies. Each reply's headers are read first, then its
     * body by Content-Length or chunked transfer-encoding, so no body byte can leak into the
     * tunnel that follows.
     */
    private fun consumeHttpReplies(input: PushbackInputStream, expected: Int) {
        repeat(expected.coerceIn(1, MAX_HTTP_REPLIES)) { index ->
            val head = ByteArray(PEEK_BYTES)
            var filled = 0
            while (filled < head.size) {
                val read = input.read(head, filled, head.size - filled)
                if (read < 0) break
                filled += read
            }
            if (filled == 0) throw IOException("connection closed before any reply (payload rejected?)")
            if (filled < head.size || !head.contentEquals(HTTP_MAGIC)) {
                throw IOException("proxy did not return an HTTP reply (payload rejected?)")
            }
            val block = ByteArrayOutputStream()
            block.write(head)
            while (!endsWithBlankLine(block)) {
                val b = input.read()
                if (b < 0) throw IOException("connection closed in the middle of the reply")
                block.write(b)
                if (block.size() > MAX_HEADER_BYTES) throw IOException("reply headers too large")
            }
            val lines = String(block.toByteArray(), Charsets.ISO_8859_1).split("\r\n", "\n")
            val statusLine = lines.first().trim()
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("unreadable status line: $statusLine")
            log("server replied: $statusLine")
            if (status >= 400) throw IOException("payload rejected: $statusLine")
            val headers = lines.drop(1).mapNotNull { line ->
                val sep = line.indexOf(':')
                if (sep <= 0) null else line.substring(0, sep).trim().lowercase() to line.substring(sep + 1).trim()
            }.toMap()
            if (headers["connection"]?.split(',')?.any { it.trim().equals("close", ignoreCase = true) } == true) {
                throw IOException("payload reply says Connection: close; the connection cannot be reused for the tunnel")
            }
            consumeBody(input, status, headers)
            log("reply ${index + 1} consumed (status $status)")
        }
    }

    private fun consumeBody(input: InputStream, status: Int, headers: Map<String, String>) {
        val chunked = headers["transfer-encoding"]?.split(',')?.any { it.trim().equals("chunked", ignoreCase = true) } == true
        if (chunked) {
            while (true) {
                val sizeLine = input.readLineCrlf() ?: throw IOException("connection closed in chunked body")
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16)
                    ?: throw IOException("unreadable chunk size: $sizeLine")
                if (size == 0) {
                    // Trailers up to the blank line.
                    while (true) {
                        val trailer = input.readLineCrlf() ?: throw IOException("connection closed in chunk trailers")
                        if (trailer.isEmpty()) return
                    }
                }
                input.readExactBytes(size)
                val crlf = input.readExactBytes(2)
                if (crlf[0] != '\r'.code.toByte() || crlf[1] != '\n'.code.toByte()) {
                    throw IOException("malformed chunk ending")
                }
            }
        }
        val length = headers["content-length"]?.toLongOrNull()
        if (length != null) {
            if (length < 0 || length > MAX_BODY_BYTES) throw IOException("unreasonable Content-Length: $length")
            var remaining = length
            val buffer = ByteArray(PUMP_BUFFER)
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) throw IOException("connection closed in reply body")
                remaining -= read
            }
            return
        }
        // No framing: 1xx / 204 / 304 never have a body; anything else is treated as bodyless
        // (a close-delimited body cannot be consumed without closing the tunnel).
        if (status !in 100..199 && status != 204 && status != 304) {
            log("reply $status has no Content-Length or chunked encoding; assuming an empty body")
        }
    }

    private fun splice(fromClient: InputStream, toClient: OutputStream, upstream: Socket) {
        val upstreamOut = upstream.getOutputStream()
        val upstreamIn = upstream.getInputStream()
        val pumpUp = Thread({
            runCatching { fromClient.pumpInto(upstreamOut) }
            // Half-close: the engine is done sending; the proxy may still answer.
            runCatching { upstream.shutdownOutput() }
        }, "payload-shim-up").apply { isDaemon = true; start() }
        runCatching { upstreamIn.pumpInto(toClient) }
        runCatching { upstream.close() }
        pumpUp.interrupt()
    }

    private fun InputStream.readExactBytes(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = read(bytes, filled, count - filled)
            if (read < 0) throw EOFException()
            filled += read
        }
        return bytes
    }

    /** Reads one CRLF-terminated line (without the CRLF); null on EOF before any byte. */
    private fun InputStream.readLineCrlf(): String? {
        val out = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = read()
            if (b < 0) return if (sawAny) String(out.toByteArray(), Charsets.ISO_8859_1) else null
            sawAny = true
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return String(out.toByteArray(), Charsets.ISO_8859_1)
    }

    private fun InputStream.pumpInto(sink: OutputStream) {
        val buffer = ByteArray(PUMP_BUFFER)
        while (true) {
            val read = read(buffer)
            if (read < 0) return
            sink.write(buffer, 0, read)
            sink.flush()
        }
    }

    private fun OutputStream.sendAll(bytes: ByteArray) {
        write(bytes)
        flush()
    }

    private fun OutputStream.socksReply(status: Int) {
        val reply = ByteArray(10)
        reply[0] = SOCKS_VERSION.toByte()
        reply[1] = status.toByte()
        reply[3] = ADDR_IPV4.toByte()
        sendAll(reply)
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 30_000
        const val REPLY_TIMEOUT_MS = 15_000
        const val PUMP_BUFFER = 16384
        const val PEEK_BYTES = 5

        const val SOCKS_VERSION = 0x05
        const val METHOD_NO_AUTH = 0x00
        const val CMD_CONNECT = 0x01
        const val ADDR_IPV4 = 0x01
        const val ADDR_DOMAIN = 0x03
        const val ADDR_IPV6 = 0x04
        const val REPLY_SUCCEEDED = 0x00
        const val REPLY_GENERAL_FAILURE = 0x01
        const val REPLY_REFUSED = 0x05
        const val REPLY_COMMAND_UNSUPPORTED = 0x07
        const val REPLY_ADDRESS_TYPE_UNSUPPORTED = 0x08

        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_BODY_BYTES = 16 * 1024 * 1024
        const val MAX_HTTP_REPLIES = 5
        val HTTP_MAGIC = "HTTP/".toByteArray(Charsets.US_ASCII)
        val REQUEST_END = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
    }
}

private fun ByteArray.countMatches(needle: ByteArray): Int {
    if (needle.isEmpty() || size < needle.size) return 0
    var count = 0
    var i = 0
    while (i <= size - needle.size) {
        if (sliceArray(i until i + needle.size).contentEquals(needle)) {
            count++
            i += needle.size
        } else {
            i++
        }
    }
    return count
}

private fun endsWithBlankLine(block: ByteArrayOutputStream): Boolean {
    val size = block.size()
    if (size < 2) return false
    val bytes = block.toByteArray()
    if (bytes[size - 1] == '\n'.code.toByte() && bytes[size - 2] == '\n'.code.toByte()) return true
    return size >= 4 && bytes[size - 4] == '\r'.code.toByte() && bytes[size - 3] == '\n'.code.toByte() &&
        bytes[size - 2] == '\r'.code.toByte() && bytes[size - 1] == '\n'.code.toByte()
}
