package app.neoread.android

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var status: View
    private lateinit var statusText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var retry: Button
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingOpen: Uri? = null

    private val filePicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val callback = fileCallback
        fileCallback = null
        if (callback == null) return@registerForActivityResult
        val data = result.data
        val uris = mutableListOf<Uri>()
        data?.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) uris += clip.getItemAt(i).uri
        }
        data?.data?.let { uris += it }
        callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        webView = findViewById(R.id.webview)
        status = findViewById(R.id.status)
        statusText = findViewById(R.id.status_text)
        progress = findViewById(R.id.progress)
        retry = findViewById(R.id.retry)
        pendingOpen = intent?.data ?: intent?.getParcelableExtra(Intent.EXTRA_STREAM)
        retry.setOnClickListener { boot() }
        configureWebView()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    webView.evaluateJavascript(
                        "(function(){try{return window.__neoreadHandleBack&&window.__neoreadHandleBack()?'1':'0'}catch(e){return '0'}})()",
                    ) { value ->
                        if (value != "\"1\"" && value != "1") {
                            if (webView.canGoBack()) webView.goBack() else moveTaskToBack(true)
                        }
                    }
                }
            },
        )
        boot()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingOpen = intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM)
        pendingOpen?.let { importShared(it) }
    }

    override fun onPause() {
        webView.evaluateJavascript(
            "window.dispatchEvent(new Event('pagehide'));document.dispatchEvent(new Event('visibilitychange'));",
            null,
        )
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) NeoReadServer.stop()
        webView.destroy()
        super.onDestroy()
    }

    private fun boot() {
        status.visibility = View.VISIBLE
        webView.visibility = View.GONE
        progress.visibility = View.VISIBLE
        retry.visibility = View.GONE
        statusText.setText(R.string.starting)
        thread(name = "neoread-boot") {
            try {
                val endpoint = NeoReadServer.start()
                runOnUiThread { showReader(endpoint) }
            } catch (error: Exception) {
                runOnUiThread {
                    progress.visibility = View.GONE
                    retry.visibility = View.VISIBLE
                    statusText.text = getString(R.string.start_failed) + "\n" + (error.message ?: "")
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = "$userAgentString NeoReadAndroid"
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.addJavascriptInterface(
            NeoReadBridge(this) { dark -> runOnUiThread { applySystemBars(dark) } },
            "NeoReadAndroidNative",
        )
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "127.0.0.1" || url.host == "localhost") return false
                if (url.scheme == "http" || url.scheme == "https") {
                    startActivity(Intent(Intent.ACTION_VIEW, url))
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(injectHostScript(), null)
                pendingOpen?.let {
                    pendingOpen = null
                    importShared(it)
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = filePathCallback
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(
                        Intent.EXTRA_MIME_TYPES,
                        arrayOf("application/pdf", "application/epub+zip", "application/octet-stream"),
                    )
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                filePicker.launch(intent)
                return true
            }
        }
    }

    private fun showReader(endpoint: ServerEndpoint) {
        status.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl("${endpoint.url}/#token=${endpoint.token}")
    }

    private fun applySystemBars(dark: Boolean) {
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
        AppCompatDelegate.setDefaultNightMode(
            if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
        )
    }

    private fun injectHostScript(): String {
        return """
            (function(){
              if (!window.NeoReadAndroidNative) return;
              window.neoreadAndroid = {
                platform: 'android',
                openExternal: function(url){ NeoReadAndroidNative.openExternal(String(url||'')); },
                setAppearance: function(mode){ NeoReadAndroidNative.setAppearance(String(mode||'')); },
                writeClipboardText: function(text){ NeoReadAndroidNative.writeClipboardText(String(text||'')); }
              };
              document.documentElement.dataset.platform = 'android';
              document.documentElement.classList.add('android-host');
            })();
        """.trimIndent()
    }

    private fun importShared(uri: Uri) {
        thread {
            try {
                val name = queryName(uri) ?: "shared.bin"
                val dest = File(cacheDir, "import-$name")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: return@thread
                val endpoint = NeoReadServer.endpoint() ?: return@thread
                val library = if (name.endsWith(".pdf", true)) "papers" else "books"
                upload(endpoint, dest, name, library)
                dest.delete()
                runOnUiThread { webView.reload() }
            } catch (_: Exception) {
            }
        }
    }

    private fun queryName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) return cursor.getString(0)
            }
        return uri.lastPathSegment
    }

    private fun upload(endpoint: ServerEndpoint, file: File, name: String, library: String) {
        val boundary = "----NeoRead${System.currentTimeMillis()}"
        val connection = java.net.URL("${endpoint.url}/api/documents").openConnection() as java.net.HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Authorization", "Bearer ${endpoint.token}")
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        connection.outputStream.use { out ->
            fun write(text: String) = out.write(text.toByteArray())
            write("--$boundary\r\nContent-Disposition: form-data; name=\"library\"\r\n\r\n$library\r\n")
            write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\nContent-Type: application/octet-stream\r\n\r\n")
            file.inputStream().use { it.copyTo(out) }
            write("\r\n--$boundary--\r\n")
        }
        connection.inputStream.close()
        connection.disconnect()
    }
}
