package com.zenn.jarvis

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Ears (Groq Whisper) and mouth (ElevenLabs, with the phone's own voice as backup). */
class Speech(private val ctx: Context, private val prefs: Prefs) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var tts: TextToSpeech? = null
    private val ttsReady = CountDownLatch(1)
    @Volatile private var ttsOk = false

    init {
        tts = TextToSpeech(ctx) { status ->
            ttsOk = status == TextToSpeech.SUCCESS
            ttsReady.countDown()
        }
    }

    /** Short beep so you know Jarvis is listening. */
    fun chime() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 150)
            Thread.sleep(200)
            tg.release()
        } catch (_: Exception) {
        }
    }

    fun transcribe(pcm: ShortArray, sampleRate: Int): String {
        if (!prefs.hasGroq) return VoskModels.transcribe(ctx, pcm, sampleRate)
        return try {
            transcribeGroq(pcm, sampleRate)
        } catch (e: java.io.IOException) {
            VoskModels.transcribe(ctx, pcm, sampleRate)
        }
    }

    private fun transcribeGroq(pcm: ShortArray, sampleRate: Int): String {
        val wav = Audio.toWav(pcm, sampleRate)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "json")
            .addFormDataPart("prompt", "Jarvis, set an alarm, set a timer, open the app.")
            .addFormDataPart("file", "command.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer ${prefs.groqKey}")
            .post(body)
            .build()
        http.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw ApiException("Groq", resp.code, txt)
            return JSONObject(txt).optString("text").trim()
        }
    }

    fun speak(text: String) {
        val clean = text.replace(Regex("[*#`_>|]"), "").trim()
        if (clean.isEmpty()) return
        if (prefs.elevenKey.isNotBlank() && prefs.elevenVoiceId.isNotBlank()) {
            try {
                speakEleven(clean)
                return
            } catch (e: Exception) {
                JarvisState.add("system", "ElevenLabs voice failed (${Errors.friendly(e)}). Using the phone voice.")
            }
        }
        speakLocal(clean)
    }

    private fun speakEleven(text: String) {
        val json = JSONObject().put("text", text).put("model_id", prefs.elevenModel)
        val req = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/${prefs.elevenVoiceId}?output_format=mp3_44100_128")
            .header("xi-api-key", prefs.elevenKey)
            .header("Accept", "audio/mpeg")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val file = File(ctx.cacheDir, "reply.mp3")
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw ApiException("ElevenLabs", resp.code, resp.body?.string().orEmpty())
            val body = resp.body ?: throw ApiException("ElevenLabs", resp.code, "empty")
            file.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        playFile(file)
    }

    private fun playFile(f: File) {
        val done = CountDownLatch(1)
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { done.countDown() }
            mp.setOnErrorListener { _, _, _ -> done.countDown(); true }
            mp.prepare()
            mp.start()
            done.await(mp.duration.toLong() + 5000, TimeUnit.MILLISECONDS)
        } finally {
            mp.release()
        }
    }

    /** The phone's built-in voice (backup, and works offline). */
    fun speakLocal(text: String) {
        ttsReady.await(4, TimeUnit.SECONDS)
        val t = tts ?: return
        if (!ttsOk) return
        val hebrew = text.any { it in '֐'..'׿' }
        t.setLanguage(if (hebrew) Locale.forLanguageTag("he-IL") else Locale.UK)
        t.setPitch(0.9f)
        val done = CountDownLatch(1)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { done.countDown() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { done.countDown() }
            override fun onError(utteranceId: String?, errorCode: Int) { done.countDown() }
        })
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-${System.nanoTime()}")
        done.await(40, TimeUnit.SECONDS)
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
    }
}
