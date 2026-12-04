package com.zenn.jarvis

import android.app.AlarmManager
import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Jarvis's free, offline brain: understands the everyday commands without any AI key.
 * (With a Groq key, the smarter Brain is used instead and this is the backup.)
 */
class LocalBrain(private val ctx: Context, private val prefs: Prefs, private val actions: Actions) {

    fun ask(raw: String): String {
        val t = normalize(raw)
        return when {
            Regex("\\b(hi|hello|hey|good (morning|evening|afternoon))\\b").containsMatchIn(t) && t.split(" ").size <= 4 ->
                "At your service, sir."

            t.contains("timer") -> timer(t)

            t.contains("alarm") && Regex("\\b(cancel|delete|remove|turn off|stop)\\b").containsMatchIn(t) -> {
                val (h, m) = parseClock(t) ?: return "Which alarm should I turn off, sir? Tell me the time."
                speakResult(actions.run("cancel_alarm", args("hour" to h, "minute" to m)), "I've asked the clock to turn off that alarm, sir.")
            }

            t.contains("alarm") && Regex("\\b(next|when|what time is my|do i have)\\b").containsMatchIn(t) -> {
                val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val next = am.nextAlarmClock ?: return "You have no alarms set, sir."
                "Your next alarm is " + SimpleDateFormat("EEEE 'at' h:mm a", Locale.UK).format(Date(next.triggerTime)) + ", sir."
            }

            t.contains("alarm") || t.startsWith("wake me") -> alarm(t)

            Regex("\\b(open|launch|start)\\b (.+)").find(t) != null -> {
                val name = Regex("\\b(open|launch|start)\\b (.+)").find(t)!!.groupValues[2]
                    .replace(Regex("\\b(the|app|application|please)\\b"), "").trim()
                if (name.isEmpty()) return "Which app, sir?"
                val r = actions.run("open_app", args("name" to name))
                if (r.startsWith("ok")) "Opening ${r.substringAfter("opened ").substringBefore(" (")}, sir." else "I couldn't find an app called $name, sir."
            }

            t.contains("battery") -> {
                val r = actions.run("battery_status", args())
                "Your " + r.replace("battery ", "battery is at ") + ", sir."
            }

            Regex("\\bwhat time\\b|\\btime is it\\b").containsMatchIn(t) ->
                "It's " + SimpleDateFormat("h:mm a", Locale.UK).format(Date()) + ", sir."

            Regex("\\bwhat day\\b|\\bthe date\\b|\\bwhat date\\b").containsMatchIn(t) ->
                "Today is " + SimpleDateFormat("EEEE, d MMMM", Locale.UK).format(Date()) + ", sir."

            Regex("\\bwhat do you (remember|know)\\b").containsMatchIn(t) -> {
                val m = prefs.memories
                if (m.isEmpty()) "You haven't asked me to remember anything yet, sir."
                else "You asked me to remember: " + m.joinToString(". ") + "."
            }

            Regex("^(please )?remember (that )?(.+)").find(t) != null -> {
                prefs.addMemory(Regex("^(please )?remember (that )?(.+)").find(t)!!.groupValues[3])
                "Noted, sir. I'll remember that."
            }

            Regex("^forget (that |about )?(.+)").find(t) != null -> {
                val ok = prefs.removeMemory(Regex("^forget (that |about )?(.+)").find(t)!!.groupValues[2])
                if (ok) "Forgotten, sir." else "I don't have anything like that saved, sir."
            }

            Regex("\\b(thank you|thanks)\\b").containsMatchIn(t) -> "Always a pleasure, sir."

            Regex("\\bwho are you\\b|\\byour name\\b").containsMatchIn(t) ->
                "I'm Jarvis, sir. Your personal assistant."

            else -> if (prefs.groqKey.isBlank())
                "I can do alarms, timers, apps, the time and your battery. To answer questions like that, add a free Groq key in my settings, sir."
            else "I'm offline at the moment, sir, so I can only do alarms, timers and apps."
        }
    }

    // ---------------------------------------------------------------- alarms

    private fun alarm(t: String): String {
        // "in 20 minutes" / "in 8 hours"
        val rel = Regex("\\bin (\\d+) (minute|hour)s?\\b").find(t)
        val (h, m) = if (rel != null) {
            val n = rel.groupValues[1].toInt()
            val c = Calendar.getInstance()
            c.add(if (rel.groupValues[2] == "hour") Calendar.HOUR_OF_DAY else Calendar.MINUTE, n)
            c.get(Calendar.HOUR_OF_DAY) to c.get(Calendar.MINUTE)
        } else {
            parseClock(t) ?: return "For what time, sir?"
        }
        val r = actions.run("set_alarm", args("hour" to h, "minute" to m))
        val c = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }
        val said = SimpleDateFormat("h:mm a", Locale.UK).format(c.time)
        return speakResult(r, "Alarm set for $said, sir.")
    }

    /** Finds a clock time like "8 am", "7 30 pm", "6:45", "seven thirty in the evening". */
    private fun parseClock(t: String): Pair<Int, Int>? {
        val match = Regex("\\b(\\d{1,2})(?::(\\d{2})|\\s(\\d{2})\\b)?\\s*(am|pm)?").findAll(t)
            .firstOrNull { it.groupValues[1].toInt() in 0..23 } ?: return null
        var h = match.groupValues[1].toInt()
        val m = (match.groupValues[2].ifEmpty { match.groupValues[3] }).ifEmpty { "0" }.toInt().coerceIn(0, 59)
        val pm = match.groupValues[4] == "pm" || Regex("evening|tonight|at night|afternoon").containsMatchIn(t)
        val am = match.groupValues[4] == "am" || t.contains("morning")
        when {
            pm && h in 1..11 -> h += 12
            am && h == 12 -> h = 0
            !am && !pm && h in 1..11 -> {
                // No am/pm said: pick whichever comes first from now.
                val now = Calendar.getInstance()
                val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                fun minsUntil(hh: Int) = ((hh * 60 + m) - nowMin + 1440) % 1440
                if (minsUntil(h + 12) < minsUntil(h)) h += 12
            }
        }
        return h to m
    }

    // ---------------------------------------------------------------- timers

    private fun timer(t: String): String {
        var secs = 0
        if (t.contains("half an hour")) secs += 1800
        Regex("\\b(\\d+) (hour|minute|second)s?\\b").findAll(t).forEach {
            val n = it.groupValues[1].toInt()
            secs += when (it.groupValues[2]) { "hour" -> n * 3600; "minute" -> n * 60; else -> n }
        }
        if (secs == 0) {
            when {
                Regex("\\b(a|an|one) hour\\b").containsMatchIn(t) -> secs = 3600
                Regex("\\b(a|an|one) minute\\b").containsMatchIn(t) -> secs = 60
                else -> return "For how long, sir?"
            }
        }
        val r = actions.run("set_timer", args("seconds" to secs))
        val said = buildList {
            if (secs >= 3600) add("${secs / 3600} hour" + if (secs / 3600 > 1) "s" else "")
            if (secs % 3600 >= 60) add("${secs % 3600 / 60} minute" + if (secs % 3600 / 60 > 1) "s" else "")
            if (secs % 60 > 0) add("${secs % 60} second" + if (secs % 60 > 1) "s" else "")
        }.joinToString(" and ")
        return speakResult(r, "Timer set for $said, sir.")
    }

    // ---------------------------------------------------------------- helpers

    private fun speakResult(result: String, ok: String): String = when {
        result.startsWith("failed") -> "I couldn't do that, sir: ${result.removePrefix("failed: ")}."
        result.contains("Display over other apps") -> "$ok But please turn on Display over other apps for me, or Android may block it."
        else -> ok
    }

    private fun args(vararg pairs: Pair<String, Any>) =
        org.json.JSONObject().apply { pairs.forEach { (k, v) -> put(k, v) } }

    private val units = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
        "thirteen" to 13, "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17,
        "eighteen" to 18, "nineteen" to 19
    )
    private val tens = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50)

    /** Lowercase, tidy, and turn number words into digits ("seven thirty a m" -> "7 30 am"). */
    private fun normalize(raw: String): String {
        var s = raw.lowercase(Locale.US)
            .replace(Regex("[,.!?']"), " ")
            .replace(Regex("\\ba ?m\\b"), "am")
            .replace(Regex("\\bp ?m\\b"), "pm")
            .replace(Regex("\\bo ?clock\\b"), "")
            .replace(Regex("\\s+"), " ").trim()
        s = s.replace(Regex("\\b(\\d{1,2})(am|pm)\\b"), "$1 $2")
        val toks = s.split(" ")
        val out = ArrayList<String>()
        var i = 0
        while (i < toks.size) {
            val w = toks[i]
            val ten = tens[w]
            val unit = units[w]
            when {
                ten != null -> {
                    val next = toks.getOrNull(i + 1)?.let { units[it] }
                    if (next != null && next in 1..9) { out.add((ten + next).toString()); i++ } else out.add(ten.toString())
                }
                unit != null && !(w == "one" && toks.getOrNull(i + 1) in setOf<String?>("hour", "minute")) -> out.add(unit.toString())
                else -> out.add(w)
            }
            i++
        }
        return out.joinToString(" ")
    }
}
