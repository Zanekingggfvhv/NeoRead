package app.neoread.android

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class AndroidOCREndpoint(val url: String, val token: String)

/**
 * Loopback-only OCR bridge. The Go server calls it with a per-launch bearer
 * token; requests never leave 127.0.0.1.
 */
object AndroidOCRBridge {
    private const val TAG = "AndroidOCRBridge"
    const val ENABLED = true

    private val running = AtomicBoolean(false)
    private val endpointRef = AtomicReference<AndroidOCREndpoint?>()
    private val socketRef = AtomicReference<ServerSocket?>()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "neoread-ocr").apply { isDaemon = true }
    }
    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun start(): AndroidOCREndpoint? {
        if (!ENABLED) return null
        endpointRef.get()?.let { return it }
        val token = randomToken()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        socketRef.set(server)
        running.set(true)
        val endpoint = AndroidOCREndpoint("http://127.0.0.1:${server.localPort}", token)
        endpointRef.set(endpoint)
        Thread({
            while (running.get()) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                executor.execute { handle(client, token) }
            }
        }, "neoread-ocr-accept").apply { isDaemon = true }.start()
        Log.i(TAG, "listening on loopback")
        return endpoint
    }

    @Synchronized
    fun stop() {
        running.set(false)
        endpointRef.set(null)
        try {
            socketRef.getAndSet(null)?.close()
        } catch (_: Exception) {
        }
        AndroidOCREngine.close()
    }

    fun endpoint(): AndroidOCREndpoint? = endpointRef.get()

    private fun handle(client: Socket, token: String) {
        client.soTimeout = 90_000
        try {
            client.use { socket ->
                val input = BufferedInputStream(socket.getInputStream())
                val request = readRequest(input) ?: return write(socket, 400, """{"error":"bad request"}""")
                if (request.method == "GET" && request.path == "/health") {
                    write(socket, 200, """{"ok":true}""")
                    return
                }
                if (request.method != "POST" || request.path != "/v1/ocr") {
                    write(socket, 404, """{"error":"not found"}""")
                    return
                }
                if (request.authorization != "Bearer $token") {
                    write(socket, 401, """{"error":"unauthorized"}""")
                    return
                }
                val body = JSONObject(request.body.ifBlank { "{}" })
                val path = body.optString("path")
                val page = body.optInt("page")
                val pdf = sandboxPDF(path) ?: run {
                    write(socket, 403, """{"error":"path rejected"}""")
                    return
                }
                val result = AndroidOCREngine.recognizePage(pdf, page)
                write(socket, 200, result.toString())
            }
        } catch (error: Exception) {
            Log.w(TAG, "ocr request failed: ${error.javaClass.simpleName}")
            try {
                write(client, 500, """{"error":"ocr failed"}""")
            } catch (_: Exception) {
            }
        }
    }

    private fun sandboxPDF(path: String): File? {
        if (path.isBlank()) return null
        val library = File(appContext.filesDir, "library").canonicalFile
        val target = File(path).canonicalFile
        if (!target.isFile || !target.name.endsWith(".pdf", ignoreCase = true)) return null
        val root = library.path
        if (target.path != root && !target.path.startsWith(root + File.separator)) return null
        return target
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val authorization: String,
        val body: String,
    )

    private fun readRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = ArrayList<Byte>(1024)
        var match = 0
        while (headerBytes.size < 16_384) {
            val next = input.read()
            if (next < 0) return null
            headerBytes.add(next.toByte())
            match = when {
                match == 0 && next == '\r'.code -> 1
                match == 1 && next == '\n'.code -> 2
                match == 2 && next == '\r'.code -> 3
                match == 3 && next == '\n'.code -> 4
                next == '\r'.code -> 1
                else -> 0
            }
            if (match == 4) break
        }
        if (match != 4) return null
        val header = headerBytes.toByteArray().toString(Charsets.US_ASCII)
        val lines = header.split("\r\n")
        val parts = lines.firstOrNull()?.split(" ") ?: return null
        if (parts.size < 2) return null
        var authorization = ""
        var length = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            if (name.equals("Authorization", ignoreCase = true)) authorization = value
            if (name.equals("Content-Length", ignoreCase = true)) length = value.toIntOrNull() ?: 0
        }
        if (length < 0 || length > 16_384) return null
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return null
            read += n
        }
        return HttpRequest(parts[0], parts[1].substringBefore('?'), authorization, body.toString(Charsets.UTF_8))
    }

    private fun write(socket: Socket, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val header = "HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().use { out ->
            out.write(header.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }
    }

    private fun randomToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
