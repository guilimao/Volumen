package dev.volumen.android

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class LocalImageServer(
    private val firstImage: ByteArray,
    private val secondImage: ByteArray,
    private val gifImage: ByteArray,
) : Closeable {
    private val server = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
    private val worker = thread(name = "local-image-server", isDaemon = true) {
        while (!server.isClosed) {
            try {
                server.accept().use(::serve)
            } catch (_: Exception) {
                if (!server.isClosed) continue
            }
        }
    }

    val imageUrl: String get() = "${baseUrl}/image.png"
    val gifUrl: String get() = "${baseUrl}/animation.gif"
    val galleryUrl: String get() = "${baseUrl}/gallery"
    val emptyUrl: String get() = "${baseUrl}/empty"

    private val baseUrl: String get() = "http://127.0.0.1:${server.localPort}"

    private fun serve(socket: Socket) {
        socket.soTimeout = 5_000
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = reader.readLine() ?: return
        val path = request.substringAfter(' ').substringBefore(' ')
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        val (data, type) = when (path) {
            "/gallery" -> """
                <html><head><title>Local Gallery</title></head><body>
                <img src="/a.png"><img src="/b.png">
                </body></html>
            """.trimIndent().toByteArray() to "text/html"
            "/empty" -> "<html><body><p>No downloadable media here.</p></body></html>".toByteArray() to "text/html"
            "/a.png", "/image.png" -> firstImage to "image/png"
            "/b.png" -> secondImage to "image/png"
            "/animation.gif" -> gifImage to "image/gif"
            else -> return
        }
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: ${data.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(headers)
            write(data)
            flush()
        }
    }

    override fun close() {
        server.close()
        worker.join(1_000)
    }
}
