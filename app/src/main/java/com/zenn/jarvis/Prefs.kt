package com.zenn.jarvis

import android.content.Context
import org.json.JSONArray

/** Everything Jarvis saves on the phone: your keys, settings and memories. */
class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    private fun str(key: String, def: String = ""): String = p.getString(key, def)?.trim().orEmpty().ifBlank { def }
    private fun put(key: String, value: String) = p.edit().putString(key, value.trim()).apply()

    var userName: String
        get() = str("name", "Zenn")
        set(v) = put("name", v)

    var groqKey: String
        get() = str("groq")
        set(v) = put("groq", v)

    var groqModel: String
        get() = str("groq_model", DEFAULT_GROQ_MODEL)
        set(v) = put("groq_model", v)

    var elevenKey: String
        get() = str("eleven")
        set(v) = put("eleven", v)

    var elevenVoiceId: String
        get() = str("eleven_voice", DEFAULT_VOICE_ID)
        set(v) = put("eleven_voice", v)

    var elevenModel: String
        get() = str("eleven_model", DEFAULT_ELEVEN_MODEL)
        set(v) = put("eleven_model", v)

    /** True while you want Jarvis running (so it comes back after a restart). */
    var enabled: Boolean
        get() = p.getBoolean("enabled", false)
        set(v) = p.edit().putBoolean("enabled", v).apply()

    /** Groq is optional now: without it Jarvis uses its free offline brain. */
    val hasGroq: Boolean get() = groqKey.isNotBlank()

    var memories: List<String>
        get() = try {
            val a = JSONArray(p.getString("mem", "[]"))
            List(a.length()) { a.getString(it) }
        } catch (e: Exception) {
            emptyList()
        }
        set(v) = p.edit().putString("mem", JSONArray(v).toString()).apply()

    fun addMemory(fact: String) {
        val f = fact.trim()
        if (f.isNotEmpty()) memories = (memories + f).takeLast(50)
    }

    fun removeMemory(fact: String): Boolean {
        val q = fact.lowercase().trim()
        val old = memories
        val keep = old.filterNot { val m = it.lowercase(); m.contains(q) || q.contains(m) }
        memories = keep
        return keep.size != old.size
    }

    companion object {
        const val DEFAULT_GROQ_MODEL = "openai/gpt-oss-120b"
        // "George" – a calm British ElevenLabs voice that works on the free plan. Swap in any voice ID you like.
        const val DEFAULT_VOICE_ID = "JBFqnCBsd6RMkjVDRZzb"
        const val DEFAULT_ELEVEN_MODEL = "eleven_flash_v2_5"
    }
}
