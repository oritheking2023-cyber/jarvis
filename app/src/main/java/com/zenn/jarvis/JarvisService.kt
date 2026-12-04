package com.zenn.jarvis

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioRecord
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import ai.picovoice.porcupine.Porcupine

/**
 * Runs in the background with a small notification, listening for "Jarvis".
 * Flow: wake word -> record your command -> (check it's you) -> speech to text -> brain -> speak.
 */
class JarvisService : Service() {

    companion object {
        private const val ACTION_RESTART = "com.zenn.jarvis.RESTART"

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java))
        }

        /** Reload settings (new keys etc.). */
        fun restart(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, JarvisService::class.java).setAction(ACTION_RESTART))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, JarvisService::class.java))
        }
    }

    @Volatile private var running = false
    private var worker: Thread? = null
    private lateinit var prefs: Prefs
    private var speech: Speech? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Notifications.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        try {
            ServiceCompat.startForeground(this, Notifications.ID_SERVICE, Notifications.service(this), type)
        } catch (e: Exception) {
            JarvisState.fail("Android didn't let me start listening in the background. Open Jarvis and tap Wake Jarvis.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESTART) stopLoop()
        if (worker?.isAlive != true) startLoop()
        return START_STICKY
    }

    private fun startLoop() {
        running = true
        if (speech == null) speech = Speech(applicationContext, prefs)
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis::listening").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        worker = Thread({ runLoop() }, "jarvis-loop").also { it.start() }
    }

    private fun stopLoop() {
        running = false
        try { worker?.join(3000) } catch (_: InterruptedException) {}
        worker = null
    }

    override fun onDestroy() {
        stopLoop()
        speech?.shutdown()
        speech = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        JarvisState.status.value = JarvisState.Status.OFF
        JarvisState.level.value = 0f
        super.onDestroy()
    }

    private fun runLoop() {
        val sp = speech ?: return
        var porcupine: Porcupine? = null
        var rec: AudioRecord? = null
        var voiceId: VoiceId? = null
        try {
            JarvisState.error.value = null
            val key = prefs.picovoiceKey
            if (key.isBlank()) throw SetupException("Add your Picovoice key in Settings first, sir.")
            if (prefs.groqKey.isBlank()) throw SetupException("Add your Groq key in Settings first, sir.")

            val wake = Porcupine.Builder()
                .setAccessKey(key)
                .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
                .setSensitivity(0.65f)
                .build(applicationContext)
            porcupine = wake

            val profile = prefs.voiceProfile
            if (prefs.onlyMyVoice && profile != null) {
                voiceId = try {
                    VoiceId.create(applicationContext, key, profile)
                } catch (e: Exception) {
                    JarvisState.add("system", "Voice check is off for now: ${Errors.friendly(e)}")
                    null
                }
            }

            val brain = Brain(prefs, Actions(applicationContext, prefs))
            val frameLen = wake.frameLength
            val sampleRate = wake.sampleRate
            val r = Audio.openRecorder(sampleRate)
            rec = r
            r.startRecording()
            JarvisState.status.value = JarvisState.Status.LISTENING

            val frame = ShortArray(frameLen)
            var noise = 300.0
            while (running) {
                val n = r.read(frame, 0, frameLen)
                if (n < 0) throw IllegalStateException("the microphone stopped working (code $n)")
                if (n != frameLen) continue
                val loud = Audio.rms(frame, n)
                if (loud < noise * 3) noise = noise * 0.97 + loud * 0.03
                JarvisState.level.value = Audio.level(loud) * 0.6f

                val heardJarvis = wake.process(frame) >= 0
                if (heardJarvis || JarvisState.takeManualTrigger()) {
                    handleCommand(r, sampleRate, noise, sp, brain, voiceId)
                    Audio.drain(r)
                    if (running) JarvisState.status.value = JarvisState.Status.LISTENING
                }
            }
        } catch (e: Exception) {
            if (running) {
                JarvisState.fail(Errors.friendly(e))
                running = false
                stopSelf()
            }
        } finally {
            try { rec?.stop() } catch (_: Exception) {}
            rec?.release()
            try { porcupine?.delete() } catch (_: Exception) {}
            voiceId?.close()
            JarvisState.level.value = 0f
        }
    }

    private fun handleCommand(
        rec: AudioRecord, sampleRate: Int, noise: Double,
        sp: Speech, brain: Brain, voiceId: VoiceId?
    ) {
        try {
            JarvisState.status.value = JarvisState.Status.HEARING
            sp.chime()
            Audio.drain(rec)
            val pcm = Audio.recordCommand(rec, sampleRate, noise) { running } ?: return

            if (voiceId != null) {
                val s = voiceId.score(pcm)
                if (s < 0f) {
                    JarvisState.add("system", "Couldn't hear enough to check it was you. Try again a bit louder.")
                    return
                }
                if (s < VoiceId.THRESHOLD) {
                    JarvisState.add("system", "Ignored a voice that didn't sound like you.")
                    return
                }
            }

            JarvisState.status.value = JarvisState.Status.THINKING
            val text = sp.transcribe(pcm, sampleRate)
            if (text.length < 2) return
            JarvisState.add("you", text)

            val reply = brain.ask(text)
            JarvisState.add("jarvis", reply)
            JarvisState.status.value = JarvisState.Status.SPEAKING
            sp.speak(reply)
        } catch (e: Exception) {
            val msg = Errors.friendly(e)
            JarvisState.add("jarvis", msg)
            JarvisState.status.value = JarvisState.Status.SPEAKING
            sp.speakLocal(msg)
        }
    }
}
