package com.zenn.jarvis

import android.content.Context
import ai.picovoice.eagle.Eagle
import ai.picovoice.eagle.EagleProfile
import ai.picovoice.eagle.EagleProfiler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Checks that a command was spoken by you (Picovoice Eagle). */
class VoiceId private constructor(private val eagle: Eagle, private val profile: EagleProfile) {

    /** Returns a 0..1 "sounds like Zenn" score, or -1 if there wasn't enough voice to tell. */
    fun score(pcm: ShortArray): Float {
        val n = eagle.minProcessSamples
        if (pcm.isEmpty() || n <= 0) return -1f
        val audio = if (pcm.size < n) ShortArray(n) { pcm[it % pcm.size] } else pcm
        var best = -1f
        var i = 0
        while (i + n <= audio.size) {
            val s = eagle.process(audio.copyOfRange(i, i + n), arrayOf(profile))
            if (s != null && s.isNotEmpty()) best = max(best, s[0])
            i += n
        }
        return best
    }

    fun close() {
        try { eagle.delete() } catch (_: Exception) {}
        try { profile.delete() } catch (_: Exception) {}
    }

    companion object {
        const val THRESHOLD = 0.5f

        fun create(ctx: Context, accessKey: String, profileBytes: ByteArray): VoiceId {
            val eagle = Eagle.Builder().setAccessKey(accessKey).build(ctx)
            return VoiceId(eagle, EagleProfile(profileBytes))
        }
    }
}

/** Records you talking for ~20-30 s and builds your voice profile. */
object VoiceEnroller {
    suspend fun enroll(ctx: Context, accessKey: String, onProgress: (Float) -> Unit): ByteArray =
        withContext(Dispatchers.IO) {
            val profiler = EagleProfiler.Builder().setAccessKey(accessKey).build(ctx)
            var rec: android.media.AudioRecord? = null
            try {
                val r = Audio.openRecorder(16000)
                rec = r
                r.startRecording()
                val buf = ShortArray(profiler.frameLength)
                var pct = 0f
                while (pct < 100f && isActive) {
                    val n = r.read(buf, 0, buf.size)
                    if (n == buf.size) {
                        pct = profiler.enroll(buf)
                        onProgress(pct)
                    }
                }
                if (!isActive) throw CancellationException("cancelled")
                val profile = profiler.export()
                val bytes = profile.bytes
                profile.delete()
                bytes
            } finally {
                try { rec?.stop() } catch (_: Exception) {}
                rec?.release()
                profiler.delete()
            }
        }
}
