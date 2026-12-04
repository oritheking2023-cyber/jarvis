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

/**
 * Runs in the background with a small notification, listening for "Jarvis".
 * Flow: wake word -> record your command -> speech to text -> brain -> speak. All free.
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
        var rec: AudioRecord? = null
        var wake: org.vosk.Recognizer? = null
        try {
            JarvisState.error.value = null
            val sampleRate = 16000
            JarvisState.status.value = JarvisState.Status.THINKING
            val w = VoskModels.wakeRecognizer(applicationContext, sampleRate)
            wake = w

            val actions = Actions(applicationContext, prefs)
            val brain = Brain(prefs, actions, LocalBrain(applicationContext, prefs, actions))
            val r = Audio.openRecorder(sampleRate)
            rec = r
            r.startRecording()
            JarvisState.status.value = JarvisState.Status.LISTENING

            val frame = ShortArray(1024)
            var noise = 300.0
            while (running) {
                val n = r.read(frame, 0, frame.size)
                if (n < 0) throw IllegalStateException("the microphone stopped working (code $n)")
                if (n == 0) continue
                val loud = Audio.rms(frame, n)
                if (loud < noise * 3) noise = noise * 0.97 + loud * 0.03
                JarvisState.level.value = Audio.level(loud) * 0.6f

                val heardJarvis = if (w.acceptWaveForm(frame, n)) {
                    VoskModels.heardWake(w.result, "text")
                } else {
                    VoskModels.heardWake(w.partialResult, "partial")
                }
                if (heardJarvis || JarvisState.takeManualTrigger()) {
                    w.reset()
                    handleCommand(r, sampleRate, noise, sp, brain)
                    Audio.drain(r)
                    w.reset()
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
            try { wake?.close() } catch (_: Exception) {}
            JarvisState.level.value = 0f
        }
    }

    private fun handleCommand(rec: AudioRecord, sampleRate: Int, noise: Double, sp: Speech, brain: Brain) {
        try {
            JarvisState.status.value = JarvisState.Status.HEARING
            sp.chime()
            Audio.drain(rec)
            val pcm = Audio.recordCommand(rec, sampleRate, noise) { running } ?: return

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
