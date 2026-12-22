package com.arizerner.recipes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray

/**
 * Timers kept by Ari's Alarm app (com.arizerner.alarm, 0.1.24+), the phone's one timer app (Ari, #alarm 8745,
 * 2026-12-21: "Make sure the timers interoperate with @recipes app"). A recipe timer started here lives in Alarm:
 * its Timers tab, ring screen and notifications. When Alarm is missing, too old, or refuses a call, every function
 * here returns null and the caller uses the app's own timers (Timers.kt).
 */
object AlarmTimers {
    private val URI: Uri = Uri.parse("content://com.arizerner.alarm.alarms")

    private fun call(c: Context, method: String, extras: Bundle = Bundle()): Bundle? = try {
        c.contentResolver.call(URI, method, null, extras)?.takeIf { it.getBoolean("ok", false) }
    } catch (_: Exception) { null }

    /** Alarm's timers as JSON ({id, label, state, left, total, from}), or null to fall back. */
    fun json(c: Context): JSONArray? = call(c, "timers")?.getString("json")?.let {
        try { JSONArray(it) } catch (_: Exception) { null }
    }

    /** Start a timer in Alarm; the new timer's id, or null to fall back. [page] is the recipe page to reopen when
     *  Ari taps the timer's notification in Alarm (sent as `open`, an intent URI to this app; Alarm 0.1.26+). */
    fun start(c: Context, secs: Int, label: String, page: Uri?): String? = call(c, "timer_start", Bundle().apply {
        putInt("seconds", secs); putString("label", label)
        if (page != null) putString("open",
            Intent(Intent.ACTION_VIEW, page).setClassName(c.packageName, MainActivity::class.java.name).toUri(Intent.URI_INTENT_SCHEME))
    })?.getString("id")

    fun act(c: Context, id: String, action: String): Boolean =
        call(c, "timer_act", Bundle().apply { putString("id", id); putString("action", action) }) != null
}
