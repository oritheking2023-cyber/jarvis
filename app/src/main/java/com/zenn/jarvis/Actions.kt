package com.zenn.jarvis

import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.Settings
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** The things Jarvis can actually do on your phone. */
class Actions(private val ctx: Context, private val prefs: Prefs) {

    fun run(name: String, a: JSONObject): String = try {
        when (name) {
            "set_alarm" -> setAlarm(a.getInt("hour"), a.getInt("minute"), a.optString("label").ifBlank { "Jarvis" })
            "cancel_alarm" -> cancelAlarm(a.getInt("hour"), a.getInt("minute"))
            "next_alarm" -> nextAlarm()
            "set_timer" -> setTimer(a.getInt("seconds"), a.optString("label").ifBlank { "Jarvis" })
            "open_app" -> openApp(a.getString("name"))
            "remember" -> { prefs.addMemory(a.getString("fact")); "saved" }
            "forget" -> if (prefs.removeMemory(a.getString("fact"))) "forgotten" else "no matching memory found"
            "list_memories" -> prefs.memories.joinToString("; ").ifBlank { "nothing saved yet" }
            "battery_status" -> battery()
            else -> "unknown tool $name"
        }
    } catch (e: Exception) {
        "failed: ${e.message}"
    }

    private fun overlayNote(): String =
        if (Settings.canDrawOverlays(ctx)) ""
        else " (warning: the 'Display over other apps' permission is off, so Android may have blocked this. Tell him to turn it on in the Jarvis app.)"

    private fun launch(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(i)
        } catch (e: ActivityNotFoundException) {
            throw IllegalStateException("no app on this phone can do that")
        }
    }

    private fun setAlarm(h: Int, m: Int, label: String): String {
        require(h in 0..23 && m in 0..59) { "invalid time" }
        launch(
            Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        return "ok: alarm set for %02d:%02d".format(h, m) + overlayNote()
    }

    private fun cancelAlarm(h: Int, m: Int): String {
        launch(
            Intent(AlarmClock.ACTION_DISMISS_ALARM)
                .putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                .putExtra(AlarmClock.EXTRA_HOUR, h)
                .putExtra(AlarmClock.EXTRA_MINUTES, m)
        )
        return "requested: the Clock app was asked to turn off the %02d:%02d alarm (it may ask him to confirm on screen)".format(h, m) + overlayNote()
    }

    private fun nextAlarm(): String {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val next = am.nextAlarmClock ?: return "no alarms are set"
        return "next alarm: " + SimpleDateFormat("EEEE HH:mm", Locale.UK).format(Date(next.triggerTime))
    }

    private fun setTimer(seconds: Int, label: String): String {
        require(seconds in 1..86400) { "timer must be between 1 second and 24 hours" }
        launch(
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, label)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        return "ok: timer started for $seconds seconds" + overlayNote()
    }

    private fun openApp(name: String): String {
        val pm = ctx.packageManager
        val q = name.lowercase().trim()
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val best = apps.map { it to it.loadLabel(pm).toString() }
            .filter { (_, label) -> val l = label.lowercase(); l.isNotBlank() && (l.contains(q) || q.contains(l)) }
            .minByOrNull { (_, label) -> abs(label.length - q.length) }
            ?: return "no app called $name was found on the phone"
        val intent = pm.getLaunchIntentForPackage(best.first.activityInfo.packageName)
            ?: return "can't open ${best.second}"
        launch(intent)
        return "ok: opened ${best.second}" + overlayNote()
    }

    private fun battery(): String {
        val bm = ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return "battery $pct percent" + if (bm.isCharging) ", charging" else ", not charging"
    }
}
