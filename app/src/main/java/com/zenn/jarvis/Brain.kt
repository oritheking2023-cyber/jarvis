package com.zenn.jarvis

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Jarvis's brain: a free Groq AI model that can use tools (alarms, timers, apps...). */
class Brain(private val prefs: Prefs, private val actions: Actions, private val local: LocalBrain) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val history = ArrayList<JSONObject>()

    fun ask(text: String): String {
        if (!prefs.hasGroq) return local.ask(text)
        return try {
            askGroq(text)
        } catch (e: java.io.IOException) {
            local.ask(text) // no internet: still handle alarms, timers, apps
        }
    }

    private fun askGroq(text: String): String {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", systemPrompt()))
        history.forEach { messages.put(it) }
        val user = JSONObject().put("role", "user").put("content", text)
        messages.put(user)

        repeat(5) {
            val msg = call(messages)
            val calls = msg.optJSONArray("tool_calls")
            if (calls != null && calls.length() > 0) {
                messages.put(JSONObject().put("role", "assistant").put("content", "").put("tool_calls", calls))
                for (i in 0 until calls.length()) {
                    val c = calls.getJSONObject(i)
                    val fn = c.getJSONObject("function")
                    val args = try {
                        JSONObject(fn.optString("arguments").ifBlank { "{}" })
                    } catch (e: Exception) {
                        JSONObject()
                    }
                    val result = actions.run(fn.getString("name"), args)
                    messages.put(
                        JSONObject().put("role", "tool").put("tool_call_id", c.getString("id")).put("content", result)
                    )
                }
            } else {
                val answer = if (msg.isNull("content")) "" else msg.getString("content")
                val clean = answer.trim().ifBlank { "Done, sir." }
                history.add(user)
                history.add(JSONObject().put("role", "assistant").put("content", clean))
                while (history.size > 12) history.removeAt(0)
                return clean
            }
        }
        return "Sorry sir, I got a bit tangled up there."
    }

    private fun call(messages: JSONArray): JSONObject {
        val body = JSONObject()
            .put("model", prefs.groqModel)
            .put("messages", messages)
            .put("tools", Tools.schema)
            .put("tool_choice", "auto")
            .put("temperature", 0.6)
        if (prefs.groqModel.startsWith("openai/gpt-oss")) body.put("reasoning_effort", "low")
        val payload = body.toString()

        var lastError: ApiException? = null
        repeat(2) { // retry once if the model fumbles a tool call
            val req = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .header("Authorization", "Bearer ${prefs.groqKey}")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    return JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                }
                lastError = ApiException("Groq", resp.code, txt)
                if (!(resp.code == 400 && txt.contains("tool_use_failed"))) throw lastError!!
            }
        }
        throw lastError ?: ApiException("Groq", 0, "unknown")
    }

    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.UK).format(Date())
        val mem = prefs.memories
        return buildString {
            appendLine("You are JARVIS, ${prefs.userName}'s personal voice assistant on his Android phone, inspired by Jarvis from Iron Man.")
            appendLine("Personality: calm, intelligent, loyal and polite, with dry British wit. Address him as \"sir\".")
            appendLine("Your replies are spoken out loud, so keep them to 1-3 short sentences unless he asks for detail. No markdown, lists, emojis or symbols. Say times and numbers the way a person would say them.")
            appendLine("Reply in the language he spoke (English or Hebrew).")
            appendLine("Current local date and time: $now.")
            appendLine("Use your tools for actions: alarms, timers, opening apps, remembering things, battery. Never say you did something unless the tool result says it worked. For alarms, convert spoken times to a 24-hour hour and minute; for 'wake me up in 8 hours', work out the clock time from the current time.")
            appendLine("If he asks for something you can't do yet (calls, messages, web search, music control), say so briefly and honestly.")
            if (mem.isNotEmpty()) {
                appendLine("Things he asked you to remember:")
                mem.forEach { appendLine("- $it") }
            }
        }
    }
}

object Tools {
    private fun p(type: String, desc: String) = JSONObject().put("type", type).put("description", desc)

    private fun fn(name: String, desc: String, props: JSONObject = JSONObject(), required: List<String> = emptyList()) =
        JSONObject().put("type", "function").put(
            "function",
            JSONObject().put("name", name).put("description", desc).put(
                "parameters",
                JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))
            )
        )

    val schema: JSONArray by lazy {
        JSONArray()
            .put(
                fn(
                    "set_alarm", "Set a real alarm in the phone's Clock app.",
                    JSONObject().put("hour", p("integer", "Hour, 0-23 (24-hour clock)"))
                        .put("minute", p("integer", "Minute, 0-59"))
                        .put("label", p("string", "Optional alarm name")),
                    listOf("hour", "minute")
                )
            )
            .put(
                fn(
                    "cancel_alarm", "Turn off / dismiss an alarm at a given time in the Clock app.",
                    JSONObject().put("hour", p("integer", "Hour, 0-23")).put("minute", p("integer", "Minute, 0-59")),
                    listOf("hour", "minute")
                )
            )
            .put(fn("next_alarm", "Find out when the next alarm on the phone will ring."))
            .put(
                fn(
                    "set_timer", "Start a countdown timer in the Clock app.",
                    JSONObject().put("seconds", p("integer", "Timer length in seconds"))
                        .put("label", p("string", "Optional timer name")),
                    listOf("seconds")
                )
            )
            .put(
                fn(
                    "open_app", "Open an app on the phone by its name.",
                    JSONObject().put("name", p("string", "App name, e.g. YouTube, WhatsApp, Spotify")),
                    listOf("name")
                )
            )
            .put(
                fn(
                    "remember", "Save a fact the user asked you to remember.",
                    JSONObject().put("fact", p("string", "The fact, written as a short sentence")),
                    listOf("fact")
                )
            )
            .put(
                fn(
                    "forget", "Delete a saved fact.",
                    JSONObject().put("fact", p("string", "Words from the fact to delete")),
                    listOf("fact")
                )
            )
            .put(fn("list_memories", "List everything the user asked you to remember."))
            .put(fn("battery_status", "Get the phone's battery percentage and whether it's charging."))
    }
}
