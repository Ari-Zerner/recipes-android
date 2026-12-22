package com.arizerner.recipes

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.AlarmClock
import android.os.Bundle
import android.view.WindowManager
import android.webkit.JavascriptInterface
import org.json.JSONArray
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
 * page as window.RecipesApp: run cooking timers of its own (exact alarms, lock-screen countdown, alarm-volume ringing, Timers.kt) and keep the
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

    /** Timers live in notifications, which Android 13+ needs permission for; ask the first time one starts. */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 5)
    }

    /** Hand a timer to the phone's Clock app (start only; the page can't see or control it). False if none takes it. */
    private fun clockTimer(secs: Int, label: String): Boolean {
        val i = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label.substringBefore(" · "))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (i.resolveActivity(packageManager) == null) return false
        return try { startActivity(i); true } catch (_: Exception) { false }
    }

    private fun ours(u: Uri) = u.scheme == "https" && u.host == HOST
    private fun fromOurSite(): Boolean = ours(Uri.parse(web.url ?: ""))

    inner class Bridge {
        /** Start a timer: in Ari's Alarm app when it takes timers (AlarmTimers.kt), else the app's own (Timers.kt).
         *  Returns true so the page doesn't run its own. */
        @JavascriptInterface
        fun setTimer(seconds: Int, label: String): Boolean {
            if (seconds !in 1..86399) return false
            runOnUiThread {
                if (!fromOurSite()) return@runOnUiThread
                askNotifications()
                val l = label.take(140)
                // Ari, #alarm 8749: "Alarm first > fall back to clock app > fall back to recipes own timers"
                val where = when {
                    AlarmTimers.start(this@MainActivity, seconds, l, web.url?.let { Uri.parse(it) }?.takeIf { ours(it) }) != null -> ""
                    clockTimer(seconds, l) -> " in Clock"
                    else -> { Timers.start(this@MainActivity, seconds, l); "" }
                }
                Toast.makeText(this@MainActivity, "⏱ ${label.substringBefore(" · ").take(50)}: started$where", Toast.LENGTH_SHORT).show()
            }
            return true
        }

        /** The running timers, as JSON, for the page's timer bar: the app's own (until they finish) plus Alarm's. */
        @JavascriptInterface
        fun timers(): String {
            val own = JSONArray(Timers.json(this@MainActivity))
            val alarm = AlarmTimers.json(this@MainActivity) ?: return own.toString()
            for (i in 0 until alarm.length()) own.put(alarm.get(i))
            return own.toString()
        }

        /** pause | resume | add | cancel | stop, on one of the app's own timers or else one of Alarm's. */
        @JavascriptInterface
        fun timerAction(id: String, action: String) {
            if (action !in setOf("pause", "resume", "add", "cancel", "stop")) return
            runOnUiThread {
                if (!fromOurSite()) return@runOnUiThread
                val n = id.toLongOrNull()
                if (n != null && Timers.all(this@MainActivity).any { it.id == n }) Timers.act(this@MainActivity, n, action)
                else AlarmTimers.act(this@MainActivity, id, action)
            }
        }

        /** Open Android's share sheet (which has Copy) for a link on our own site. */
        @JavascriptInterface
        fun share(url: String, title: String) {
            runOnUiThread {
                if (!fromOurSite() || !ours(Uri.parse(url))) return@runOnUiThread
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, url)
                    putExtra(Intent.EXTRA_TITLE, title.take(140))
                }
                startActivity(Intent.createChooser(send, title.take(140)))
            }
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
