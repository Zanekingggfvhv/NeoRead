package app.neoread.android

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicReference

data class ServerEndpoint(val url: String, val token: String)

object NeoReadServer {
    private const val TAG = "NeoReadServer"
    private lateinit var appContext: Context
    private val processRef = AtomicReference<Process?>()
    private val endpointRef = AtomicReference<ServerEndpoint?>()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    @Synchronized
    fun start(): ServerEndpoint {
        endpointRef.get()?.let { existing ->
            if (healthy(existing)) return existing
            stop()
        }
        extractWebAssets()
        val library = File(appContext.filesDir, "library").apply { mkdirs() }
        val web = File(appContext.filesDir, "web")
        val binary = File(appContext.applicationInfo.nativeLibraryDir, "libneoread_server.so")
        if (!binary.exists()) {
            throw IllegalStateException("missing native server binary")
        }
        val command = listOf(
            binary.absolutePath,
            "--data", library.absolutePath,
            "--port", "0",
            "--web", web.absolutePath,
            "--connector=false",
            "--shutdown-on-stdin",
        )
        val builder = ProcessBuilder(command)
        builder.directory(library)
        builder.redirectErrorStream(false)
        val env = builder.environment()
        env["HOME"] = appContext.filesDir.absolutePath
        env["TMPDIR"] = appContext.cacheDir.absolutePath
        env["NEOREAD_PDF_TEXT_FALLBACK"] = "1"
        env["NEOREAD_PLATFORM"] = "android"
        env["NEOREAD_DOCUMENTS_DIRECTORY"] = appContext.filesDir.absolutePath
        val ocr = try {
            AndroidOCRBridge.start()
        } catch (error: Exception) {
            Log.w(TAG, "ocr bridge failed to start: ${error.javaClass.simpleName}")
            null
        }
        if (ocr != null) {
            env["NEOREAD_OCR"] = "1"
            env["NEOREAD_ANDROID_OCR"] = "1"
            env["NEOREAD_ANDROID_OCR_URL"] = ocr.url
            env["NEOREAD_ANDROID_OCR_TOKEN"] = ocr.token
        } else {
            env["NEOREAD_OCR"] = "0"
            env["NEOREAD_ANDROID_OCR"] = "0"
            env.remove("NEOREAD_ANDROID_OCR_URL")
            env.remove("NEOREAD_ANDROID_OCR_TOKEN")
        }
        env.remove("NEOREAD_NODE")
        env.remove("NEOREAD_PROCESSOR")
        env.remove("NEOREAD_AGENT")
        val process = builder.start()
        processRef.set(process)
        Thread({
            BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                reader.lineSequence().forEach { line ->
                    Log.w(TAG, line.take(2000))
                }
            }
        }, "neoread-stderr").apply { isDaemon = true }.start()

        val ready = BufferedReader(InputStreamReader(process.inputStream)).readLine()
            ?: throw IllegalStateException("server exited before readiness")
        val json = JSONObject(ready)
        val endpoint = ServerEndpoint(json.getString("url"), json.getString("token"))
        waitUntilHealthy(endpoint)
        endpointRef.set(endpoint)
        Thread({
            process.waitFor()
            Log.i(TAG, "server exited: ${process.exitValue()}")
            if (processRef.get() === process) {
                processRef.set(null)
                endpointRef.set(null)
            }
        }, "neoread-wait").apply { isDaemon = true }.start()
        return endpoint
    }

    @Synchronized
    fun stop() {
        val process = processRef.getAndSet(null)
        endpointRef.set(null)
        AndroidOCRBridge.stop()
        if (process == null) return
        try {
            process.outputStream.close()
        } catch (_: Exception) {
        }
        try {
            process.destroy()
        } catch (_: Exception) {
        }
    }

    fun endpoint(): ServerEndpoint? = endpointRef.get()

    private fun extractWebAssets() {
        val dest = File(appContext.filesDir, "web")
        dest.deleteRecursively()
        dest.mkdirs()
        copyAssetDir("web", dest)
        if (!File(dest, "index.html").exists()) {
            throw IllegalStateException("web assets missing; rebuild with apps/android/scripts/build.sh")
        }
    }

    private fun copyAssetDir(assetPath: String, dest: File) {
        val children = appContext.assets.list(assetPath) ?: return
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            appContext.assets.open(assetPath).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        dest.mkdirs()
        for (child in children) {
            copyAssetDir("$assetPath/$child", File(dest, child))
        }
    }

    private fun waitUntilHealthy(endpoint: ServerEndpoint) {
        val deadline = System.currentTimeMillis() + 20_000
        var last: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                if (healthy(endpoint)) return
            } catch (error: Exception) {
                last = error
            }
            Thread.sleep(100)
        }
        throw IllegalStateException("server health check failed", last)
    }

    private fun healthy(endpoint: ServerEndpoint): Boolean {
        val connection = URL("${endpoint.url}/api/health").openConnection() as HttpURLConnection
        connection.connectTimeout = 1000
        connection.readTimeout = 1000
        connection.requestMethod = "GET"
        return try {
            connection.responseCode == 200
        } finally {
            connection.disconnect()
        }
    }
}
