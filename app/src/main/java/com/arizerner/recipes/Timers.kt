package com.arizerner.recipes

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app's own cooking timers (Ari, keel-chat #recipes 3543: "if we can have our own timers with all the good features of
 * system ones that's great"; the Clock app can only be started from outside, not paused or cancelled). Each timer is an
 * exact alarm (so it rings on time even with the app closed or the phone asleep), shown as a live countdown in a
 * notification on the lock screen with Pause / +1 min / Cancel, and controllable from the page through window.RecipesApp.
 * When one is up, RingService rings at alarm volume (through silent mode, like the Clock) until Stop or +1 min.
 */
object Timers {
    data class T(val id: Long, val label: String, var state: String, var endAt: Long, var left: Long, val total: Long)
    // state: "run" (endAt = wall-clock ms when it's up), "pause" (left = ms remaining), "ring" (endAt = when it went off)

    private val ACTIONS = listOf("pause", "resume", "add", "cancel", "stop")
    const val RUN_CH = "running-timers"   // default importance, silent: low ("silent") ones are hidden on the lock screen
    private const val OLD_RUN_CH = "timers"
    const val RING_CH = "timer-ring"
    private const val PREFS = "timers"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized fun all(c: Context): MutableList<T> {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        return (0 until a.length()).map { i -> a.getJSONObject(i).let {
            T(it.getLong("id"), it.getString("label"), it.getString("state"), it.optLong("endAt"), it.optLong("left"), it.optLong("total"))
        } }.toMutableList()
    }

    @Synchronized private fun save(c: Context, l: List<T>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("id", it.id).put("label", it.label).put("state", it.state)
            .put("endAt", it.endAt).put("left", it.left).put("total", it.total)) }
        prefs(c).edit().putString("list", a.toString()).apply()
    }

    /** For the page: [{id, label, state, left (s), total (s)}]. */
    fun json(c: Context): String {
        val now = System.currentTimeMillis()
        val a = JSONArray()
        all(c).forEach { t ->
            val left = when (t.state) { "run" -> maxOf(0, t.endAt - now); "pause" -> t.left; else -> 0 }
            a.put(JSONObject().put("id", t.id.toString()).put("label", t.label).put("state", t.state)
                .put("left", (left + 999) / 1000).put("total", t.total / 1000))
        }
        return a.toString()
    }

    fun start(c: Context, secs: Int, label: String) {
        val now = System.currentTimeMillis()
        val t = T(now, label.ifBlank { "Timer" }, "run", now + secs * 1000L, 0, secs * 1000L)
        val l = all(c); l.add(t); save(c, l)
        schedule(c, t); show(c, t)
    }

    fun act(c: Context, id: Long, action: String) {
        val l = all(c); val t = l.find { it.id == id } ?: return
        val now = System.currentTimeMillis()
        when (action) {
            "pause" -> if (t.state == "run") { t.left = maxOf(0, t.endAt - now); t.state = "pause"; unschedule(c, t) }
            "resume" -> if (t.state == "pause") { t.endAt = now + t.left; t.state = "run"; schedule(c, t) }
            "add" -> when (t.state) {
                "run" -> { t.endAt += 60_000; schedule(c, t) }
                "pause" -> t.left += 60_000
                "ring" -> { t.state = "run"; t.endAt = now + 60_000; schedule(c, t) }
            }
            "cancel", "stop" -> { unschedule(c, t); l.remove(t); save(c, l); cancelNote(c, t); RingService.update(c); return }
            "fire" -> if (t.state == "run") { t.state = "ring"; t.endAt = now }
        }
        save(c, l)
        if (t.state == "ring") cancelNote(c, t) else show(c, t)
        RingService.update(c)
    }

    /** After a reboot or app update, put the alarms back. */
    fun reschedule(c: Context) {
        val now = System.currentTimeMillis()
        all(c).forEach { t ->
            if (t.state == "run") { if (t.endAt <= now) act(c, t.id, "fire") else { schedule(c, t); show(c, t) } }
            else if (t.state == "pause") show(c, t)
        }
        RingService.update(c)
    }

    fun ringing(c: Context) = all(c).filter { it.state == "ring" }

    private fun nid(t: T) = 1000 + (t.id % 100_000).toInt()

    private fun firePI(c: Context, t: T) = PendingIntent.getBroadcast(c, nid(t),
        Intent(c, TimerReceiver::class.java).setAction(TimerReceiver.FIRE).putExtra("id", t.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun openPI(c: Context, code: Int) = PendingIntent.getActivity(c, code,
        Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun actionPI(c: Context, t: T, action: String) = PendingIntent.getBroadcast(c, nid(t) * 8 + (ACTIONS.indexOf(action) + 1),
        Intent(c, TimerReceiver::class.java).setAction(TimerReceiver.ACT).putExtra("id", t.id).putExtra("action", action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun schedule(c: Context, t: T) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = firePI(c, t)
        try {
            // An alarm clock: exact, wakes the phone, allowed while idle (and shows the alarm icon in the status bar).
            am.setAlarmClock(AlarmManager.AlarmClockInfo(t.endAt, openPI(c, 1)), pi)
        } catch (_: SecurityException) {
            am.setExactAndAllowWhileIdleCompat(t.endAt, pi)
        }
    }

    private fun AlarmManager.setExactAndAllowWhileIdleCompat(at: Long, pi: PendingIntent) {
        try { setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
        catch (_: SecurityException) { setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) }
    }

    private fun unschedule(c: Context, t: T) { c.getSystemService(AlarmManager::class.java).cancel(firePI(c, t)) }

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel(OLD_RUN_CH)
        if (nm.getNotificationChannel(RUN_CH) == null)
            nm.createNotificationChannel(NotificationChannel(RUN_CH, "Running timers", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null); enableVibration(false)
                setShowBadge(false); lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC })
        if (nm.getNotificationChannel(RING_CH) == null)
            nm.createNotificationChannel(NotificationChannel(RING_CH, "Timer alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)   // RingService plays the alarm itself, looping, at alarm volume
                enableVibration(false); lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                setBypassDnd(true) })
    }

    /** The running/paused notification: a live countdown with controls. */
    fun show(c: Context, t: T) {
        channels(c)
        // Labels are "what · Recipe, step N" (from the page): the action as the title, the recipe underneath.
        val b = NotificationCompat.Builder(c, RUN_CH).setSmallIcon(R.drawable.ic_timer).setContentTitle(t.label.substringBefore(" · "))
            .setSubText(t.label.substringAfter(" · ", "").ifBlank { null })
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setContentIntent(openPI(c, 2))
            // Android 16+: a Live Update (status-bar chip with the countdown, top of the lock screen), like Clock's timers.
            .setRequestPromotedOngoing(true)
            .setSortKey(t.id.toString())
        if (t.state == "run") {
            b.setUsesChronometer(true).setChronometerCountDown(true).setWhen(t.endAt).setShowWhen(true)
                .addAction(0, "Pause", actionPI(c, t, "pause"))
        } else {
            b.setContentText("Paused · " + fmt(t.left) + " left").setShowWhen(false).setShortCriticalText(fmt(t.left))
                .addAction(0, "Resume", actionPI(c, t, "resume"))
        }
        b.addAction(0, "+1 min", actionPI(c, t, "add")).addAction(0, "Cancel", actionPI(c, t, "cancel"))
        try { NotificationManagerCompat.from(c).notify(nid(t), b.build()) } catch (_: SecurityException) { }
    }

    fun cancelNote(c: Context, t: T) { NotificationManagerCompat.from(c).cancel(nid(t)) }

    /** The ringing notification for one timer (full-screen on a locked phone where Android allows it). */
    fun ringNote(c: Context, t: T): android.app.Notification {
        channels(c)
        return NotificationCompat.Builder(c, RING_CH).setSmallIcon(R.drawable.ic_timer).setContentTitle("⏱ " + t.label.substringBefore(" · "))
            .setContentText("Time's up" + t.label.substringAfter(" · ", "").let { if (it.isBlank()) "" else " · $it" } + mutedNote(c)).setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true).setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setContentIntent(openPI(c, 3))
            .setFullScreenIntent(openPI(c, 4), true)
            .setUsesChronometer(true).setWhen(t.endAt)   // counts up: how long ago it went off
            .addAction(0, "Stop", actionPI(c, t, "stop")).addAction(0, "+1 min", actionPI(c, t, "add"))
            .build()
    }

    /** Says so when the phone's alarm volume is all the way down, since then a timer can only vibrate. */
    private fun mutedNote(c: Context): String {
        val am = c.getSystemService(android.media.AudioManager::class.java) ?: return ""
        return if (am.getStreamVolume(android.media.AudioManager.STREAM_ALARM) == 0) " · alarm volume is off" else ""
    }

    /** The ringing notification has its own id, so it never collides with the countdown one. */
    fun nidOf(t: T) = nid(t) + 200_000

    private fun fmt(ms: Long): String {
        val s = (ms + 999) / 1000; val h = s / 3600; val m = (s % 3600) / 60; val ss = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }
}
