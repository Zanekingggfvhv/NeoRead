package app.neoread.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface

class NeoReadBridge(
    private val context: Context,
    private val appearance: (Boolean) -> Unit,
) {
    @JavascriptInterface
    fun openExternal(url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    @JavascriptInterface
    fun setAppearance(mode: String) {
        appearance(mode == "dark")
    }

    @JavascriptInterface
    fun writeClipboardText(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("NeoRead", text))
    }
}
