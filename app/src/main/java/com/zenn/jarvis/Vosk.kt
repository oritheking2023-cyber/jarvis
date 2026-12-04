package com.zenn.jarvis

import android.content.Context
import android.content.res.AssetManager
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File

/** Free, offline speech recognition that runs on the phone (no key, no internet). */
object VoskModels {
    @Volatile private var model: Model? = null

    fun get(ctx: Context): Model {
        model?.let { return it }
        synchronized(this) {
            model?.let { return it }
            val dir = File(ctx.filesDir, "vosk-model")
            val marker = File(dir, ".ready-v1")
            if (!marker.exists()) {
                JarvisState.add("system", "Setting up Jarvis's ears (first time only, a few seconds)…")
                dir.deleteRecursively()
                copyAssets(ctx.assets, "model", dir)
                marker.createNewFile()
            }
            return Model(dir.absolutePath).also { model = it }
        }
    }

    private fun copyAssets(am: AssetManager, path: String, dest: File) {
        val children = am.list(path) ?: emptyArray()
        if (children.isEmpty()) {
            dest.parentFile?.mkdirs()
            am.open(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
        } else {
            dest.mkdirs()
            for (name in children) copyAssets(am, "$path/$name", File(dest, name))
        }
    }

    /** Listens only for the word "Jarvis". */
    fun wakeRecognizer(ctx: Context, sampleRate: Int): Recognizer =
        Recognizer(get(ctx), sampleRate.toFloat(), "[\"jarvis\", \"hey jarvis\", \"[unk]\"]")

    /** Turns a recorded command into text, offline (English). */
    fun transcribe(ctx: Context, pcm: ShortArray, sampleRate: Int): String {
        Recognizer(get(ctx), sampleRate.toFloat()).use { rec ->
            rec.acceptWaveForm(pcm, pcm.size)
            return JSONObject(rec.finalResult).optString("text").trim()
        }
    }

    fun heardWake(json: String, key: String): Boolean =
        try { JSONObject(json).optString(key).contains("jarvis") } catch (e: Exception) { false }
}
