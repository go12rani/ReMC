package dev.remc.app

import android.app.Activity
import android.os.Bundle
import android.webkit.WebView

/** WebView host for the dashboard served by the in-app HTTP server (same page a PC browser sees). */
class DashboardActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = WebView(this)
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        setContentView(w)
        w.loadUrl("http://127.0.0.1:8080/")
    }
}
