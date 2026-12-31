package com.arizerner.recipes

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/**
 * Rings while any timer is up: the phone's alarm sound, looping at alarm volume (it sounds through silent mode, like the
 * Clock app), with vibration, until every ringing timer is stopped or given +1 min. Stops by itself after 10 minutes so a
 * forgotten timer doesn't ring all night; its notification stays until dismissed.
 */
class RingService : Service() {
    companion object {
        /** Start, refresh or stop ringing to match the timers' state. */
        fun update(c: Context) {
            val i = Intent(c, RingService::class.java)
            if (Timers.ringing(c).isEmpty()) c.stopService(i)
            else try { c.startForegroundService(i) } catch (_: Exception) { }
        }
    }

    private var player: MediaPlayer? = null
    private var vib: Vibrator? = null
    private val h = Handler(Looper.getMainLooper())
    private val timeout = Runnable { quiet() }
    private var shown = setOf<Int>()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ring = Timers.ringing(this)
        if (ring.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        // The newest ringing timer carries the foreground notification; any others get their own ringing notification.
        val main = ring.last()
        val note = Timers.ringNote(this, main)
        if (Build.VERSION.SDK_INT >= 34) startForeground(Timers.nidOf(main), note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(Timers.nidOf(main), note)
        val nm = NotificationManagerCompat.from(this)
        ring.dropLast(1).forEach { try { nm.notify(Timers.nidOf(it), Timers.ringNote(this, it)) } catch (_: SecurityException) { } }
        val now = ring.map { Timers.nidOf(it) }.toSet()
        (shown - now).forEach { nm.cancel(it) }   // timers that stopped ringing
        shown = now
        all(ring.size)
        return START_NOT_STICKY
    }

    private fun all(@Suppress("UNUSED_PARAMETER") n: Int) {
        if (player == null) {
            player = startPlayer()
            vib = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
                  else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400, 600, 1400), 0))
            h.postDelayed(timeout, 10 * 60 * 1000L)
        }
    }

    /**
     * The alarm sound, trying sources until one plays. The settings provider's cached copy of the alarm tone comes first:
     * any app may read it, while the tone's own media URI (a custom alarm sound especially) can need storage permission
     * and throw, leaving only the vibration. Then the other system tones, then the app's own beep, so a timer
     * always makes a sound.
     */
    private fun startPlayer(): MediaPlayer? {
        val sources = listOfNotNull(
            Settings.System.DEFAULT_ALARM_ALERT_URI,
            RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM),
            Settings.System.DEFAULT_NOTIFICATION_URI,
            Settings.System.DEFAULT_RINGTONE_URI,
            Uri.parse("android.resource://$packageName/${R.raw.timer_beep}"),
        )
        for (uri in sources) {
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                mp.setDataSource(this, uri); mp.isLooping = true; mp.prepare()
                if (mp.duration <= 0) throw IllegalStateException("empty tone")   // "None" chosen as the alarm sound
                mp.start()
                return mp
            } catch (e: Exception) {
                Log.w("RingService", "alarm source $uri failed: $e")
                try { mp.release() } catch (_: Exception) { }
            }
        }
        return null
    }

    private fun quiet() {
        try { player?.stop(); player?.release() } catch (_: Exception) { }
        player = null; vib?.cancel(); vib = null
    }

    override fun onDestroy() {
        h.removeCallbacks(timeout); quiet()
        val nm = NotificationManagerCompat.from(this)
        shown.forEach { nm.cancel(it) }
        super.onDestroy()
    }
}
