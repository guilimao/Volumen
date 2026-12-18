package dev.volumen.android

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Small loopback server used to test the real yt-dlp pipeline without internet access. */
class LocalMediaServer(
    private val payload: ByteArray,
    private val responseDelayMillis: Long = 0,
    private val chunkSize: Int = payload.size,
    private val chunkDelayMillis: Long = 0,
) : Closeable {
    private val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
    val url: String = "http://127.0.0.1:${server.localPort}/sample.mp4"
    private val worker = thread(name = "local-media-server", isDaemon = true) {
        while (!server.isClosed) {
            try {
                server.accept().use(::serve)
            } catch (_: Exception) {
                if (!server.isClosed) continue
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = reader.readLine() ?: return
        val method = request.substringBefore(' ')
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        if (method != "GET" && method != "HEAD") return
        if (responseDelayMillis > 0) Thread.sleep(responseDelayMillis)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: video/mp4\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(headers)
            if (method == "GET") {
                if (chunkDelayMillis > 0) {
                    var offset = 0
                    while (offset < payload.size) {
                        val end = minOf(offset + chunkSize, payload.size)
                        write(payload, offset, end - offset)
                        flush()
                        Thread.sleep(chunkDelayMillis)
                        offset = end
                    }
                } else {
                    write(payload)
                }
            }
            flush()
        }
    }

    override fun close() {
        server.close()
        worker.join(1_000)
    }
}
