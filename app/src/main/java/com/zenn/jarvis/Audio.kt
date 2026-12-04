package com.zenn.jarvis

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.sqrt

/** Microphone helpers. */
object Audio {

    @SuppressLint("MissingPermission")
    fun openRecorder(sampleRate: Int): AudioRecord {
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            max(min, sampleRate * 2)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw SetupException("I can't use the microphone, sir. Check the permission, or close other apps using it.")
        }
        return rec
    }

    fun rms(buf: ShortArray, n: Int): Double {
        if (n <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until n) {
            val s = buf[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / n)
    }

    /** 0..1 loudness for the orb animation. */
    fun level(rms: Double): Float = sqrt((rms / 6000.0).coerceIn(0.0, 1.0)).toFloat()

    /** Throw away audio that piled up while Jarvis was busy. */
    fun drain(rec: AudioRecord) {
        val tmp = ShortArray(4096)
        var guard = 0
        while (guard++ < 50 && rec.read(tmp, 0, tmp.size, AudioRecord.READ_NON_BLOCKING) > 0) { /* drop */ }
    }

    /**
     * Records what you say after "Jarvis" until you stop talking.
     * Returns null if you didn't say anything.
     */
    fun recordCommand(rec: AudioRecord, sampleRate: Int, noise: Double, isRunning: () -> Boolean): ShortArray? {
        val chunk = ShortArray(sampleRate / 10) // 100 ms
        val out = ArrayList<ShortArray>()
        val threshold = max(450.0, noise * 3.0)
        var heard = false
        var silentMs = 0
        var totalMs = 0
        while (isRunning()) {
            val n = rec.read(chunk, 0, chunk.size)
            if (n <= 0) break
            out.add(chunk.copyOf(n))
            val ms = n * 1000 / sampleRate
            totalMs += ms
            val r = rms(chunk, n)
            JarvisState.level.value = level(r)
            if (r > threshold) {
                heard = true
                silentMs = 0
            } else {
                silentMs += ms
            }
            if (!heard && totalMs >= 6000) return null      // waited 6 s, nothing said
            if (heard && silentMs >= 1100) break             // you finished talking
            if (totalMs >= 15000) break                      // max 15 s
        }
        if (!heard) return null
        val total = out.sumOf { it.size }
        val result = ShortArray(total)
        var pos = 0
        for (c in out) {
            c.copyInto(result, pos)
            pos += c.size
        }
        return result
    }

    fun toWav(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataBytes = pcm.size * 2
        val bb = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray(Charsets.US_ASCII))
        bb.putInt(36 + dataBytes)
        bb.put("WAVE".toByteArray(Charsets.US_ASCII))
        bb.put("fmt ".toByteArray(Charsets.US_ASCII))
        bb.putInt(16)
        bb.putShort(1.toShort())          // PCM
        bb.putShort(1.toShort())          // mono
        bb.putInt(sampleRate)
        bb.putInt(sampleRate * 2)
        bb.putShort(2.toShort())
        bb.putShort(16.toShort())
        bb.put("data".toByteArray(Charsets.US_ASCII))
        bb.putInt(dataBytes)
        for (s in pcm) bb.putShort(s)
        return bb.array()
    }
}
