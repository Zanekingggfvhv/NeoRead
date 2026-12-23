# NeoRead Android keeps the WebView JavaScript bridge visible.
-keepclassmembers class app.neoread.android.NeoReadBridge {
    @android.webkit.JavascriptInterface <methods>;
}
