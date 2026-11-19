package com.arizerner.recipes

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Timer alarms going off, notification buttons (Pause / Resume / +1 min / Cancel / Stop), and putting alarms back after a reboot or update. */
class TimerReceiver : BroadcastReceiver() {
    companion object {
        const val FIRE = "com.arizerner.recipes.TIMER_FIRE"
        const val ACT = "com.arizerner.recipes.TIMER_ACT"
    }
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            FIRE -> Timers.act(c, i.getLongExtra("id", -1), "fire")
            ACT -> Timers.act(c, i.getLongExtra("id", -1), i.getStringExtra("action") ?: return)
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Timers.reschedule(c)
        }
    }
}
