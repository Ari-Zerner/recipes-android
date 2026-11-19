package com.arizerner.recipes

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Recipes for Android: a thin shell around https://recipes.arizerner.com (Ari, keel-chat #recipes 2911: "build me a recipes
 * app with the integrated timer"). The pages come from the site; the shell adds what a web page can't do, offered to the
 * page as window.RecipesApp: start a timer in the phone's own Clock app (real ringing, lock-screen countdown) and keep the
 * screen on while cooking.
 */
class MainActivity : ComponentActivity() {
    companion object { const val HOST = "recipes.arizerner.com"; const val ORIGIN = "https://$HOST" }
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val root = FrameLayout(this).apply { setBackgroundColor(if (night) 0xFF1B1917.toInt() else 0xFFFBF8F3.toInt()); addView(web) }
        setContentView(root)
        WindowCompat.getInsetsController(window, root).run { isAppearanceLightStatusBars = !night; isAppearanceLightNavigationBars = !night }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            textZoom = 100
            userAgentString = "$userAgentString RecipesAndroid"
        }
        web.addJavascriptInterface(Bridge(), "RecipesApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (ours(u)) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) { }   // other sites open in the browser
                return true
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        // Recreated (e.g. the system switched dark mode): stay on the same page.
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null)
            web.loadUrl(intent?.data?.takeIf { ours(it) }?.toString() ?: "$ORIGIN/")
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }

    override fun onResume() { super.onResume(); web.onResume(); Updater.check(this) }
    override fun onPause() { super.onPause(); web.onPause() }
    override fun onStop() { super.onStop(); Updater.installIfReady(this) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.takeIf { ours(it) }?.let { web.loadUrl(it.toString()) }
    }

    private fun ours(u: Uri) = u.scheme == "https" && u.host == HOST
    private fun fromOurSite(): Boolean = ours(Uri.parse(web.url ?: ""))

    inner class Bridge {
        /** Start a countdown in the phone's Clock app. Returns true if a Clock app took it. */
        @JavascriptInterface
        fun setTimer(seconds: Int, label: String): Boolean {
            var ok = false
            val latch = java.util.concurrent.CountDownLatch(1)
            runOnUiThread {
                try {
                    if (fromOurSite() && seconds in 1..86399) {
                        startActivity(Intent(AlarmClock.ACTION_SET_TIMER).apply {
                            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                            putExtra(AlarmClock.EXTRA_MESSAGE, label.take(60))
                            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                        })
                        Toast.makeText(this@MainActivity, "⏱ ${label.take(40)}: timer set", Toast.LENGTH_SHORT).show()
                        ok = true
                    }
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No Clock app took the timer", Toast.LENGTH_LONG).show()
                } finally { latch.countDown() }
            }
            latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
            return ok
        }

        /** Keep the screen on while cooking (a WebView has no Wake Lock API). */
        @JavascriptInterface
        fun keepAwake(on: Boolean) {
            runOnUiThread {
                if (!fromOurSite()) return@runOnUiThread
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}
