package com.arizerner.recipes

import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Self-update (Ari, keel-chat #recipes 3520: "make it self-updating for future versions, like other apps Keel has made for
 * me"), ported from the Keel app's Updater (ops-reviewed 2026-11-15). On opening, the app checks
 * https://recipes.arizerner.com/android/latest.json, downloads a newer APK in the background, and installs it when Recipes
 * goes to the background, so it never restarts mid-recipe. Android asks Ari to allow it once; after that, updates install
 * without a prompt (Android 12+). Android refuses any APK not signed with the same key, and this code only ever installs a
 * newer build of this same package.
 */
object Updater {
    private const val LATEST = "${MainActivity.ORIGIN}/android/latest.json"
    @Volatile private var ready: File? = null
    @Volatile private var lastCheck = 0L
    @Volatile private var askedThisRun = false

    private fun installed(c: Context): Long = c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode

    /** Download a newer build if there is one; true if one is now ready. */
    private fun fetch(app: Context): Boolean {
        val j = JSONObject(URL(LATEST).readText())
        if (j.getLong("versionCode") <= installed(app)) return false
        val url = Uri.parse(j.getString("url"))
        if (url.scheme != "https" || url.host != MainActivity.HOST) return false   // only from our own site
        val f = File(app.cacheDir, "update.apk")
        (URL(url.toString()).openConnection() as HttpURLConnection).run {
            connectTimeout = 20000; readTimeout = 60000
            inputStream.use { i -> f.outputStream().use { i.copyTo(it) } }
        }
        val info = app.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info?.packageName != app.packageName || info.longVersionCode <= installed(app)) { f.delete(); return false }
        ready = f
        return true
    }

    /** Called from onResume. */
    fun check(a: MainActivity) {
        val app = a.applicationContext
        if (ready != null) { askPermissionIfNeeded(a); return }
        val now = System.currentTimeMillis()
        if (now - lastCheck < 5 * 60 * 1000) return
        lastCheck = now
        Thread {
            try { if (fetch(app)) a.runOnUiThread { askPermissionIfNeeded(a) } } catch (_: Exception) { }
        }.start()
    }

    /** Android only lets an app install its own updates once Ari allows it (a one-time switch); ask once per run. */
    private fun askPermissionIfNeeded(a: MainActivity) {
        if (a.packageManager.canRequestPackageInstalls() || askedThisRun || a.isFinishing) return
        askedThisRun = true
        AlertDialog.Builder(a)
            .setTitle("Update ready")
            .setMessage("A new version of Recipes is ready. Turn on \"Allow from this source\" once, and future updates install by themselves.")
            .setPositiveButton("Allow") { _, _ ->
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    /** Called when Recipes goes to the background. */
    fun installIfReady(c: Context) {
        val f = ready ?: return
        val app = c.applicationContext
        if (!app.packageManager.canRequestPackageInstalls()) return
        ready = null
        Thread {
            try {
                val pi = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                val id = pi.createSession(params)
                pi.openSession(id).use { s ->
                    s.openWrite("recipes.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
                    val cb = PendingIntent.getBroadcast(app, id, Intent(app, Result::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    s.commit(cb.intentSender)
                }
            } catch (_: Exception) { }
        }.start()
    }

    /** If Android wants Ari's confirmation (first update), show it; a failure says why. */
    class Result : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                PackageInstaller.STATUS_SUCCESS -> {}
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                                  else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)
                    confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { c.startActivity(it) }
                }
                else -> Toast.makeText(c, "Recipes update didn't install: " +
                    (i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"), Toast.LENGTH_LONG).show()
            }
        }
    }
}
