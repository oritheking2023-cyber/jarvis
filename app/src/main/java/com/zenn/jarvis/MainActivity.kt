package com.zenn.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val Gray = Color(0xFF8A99A8)
private val Panel = Color(0xFF0B1118)

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        Notifications.cancelBootReminder(this)
        if (prefs.enabled && Perms.hasMic(this)) JarvisService.start(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Cyan, background = Color.Black, surface = Panel)) {
                Surface(Modifier.fillMaxSize(), color = Color.Black) {
                    var screen by remember { mutableStateOf("home") }
                    BackHandler(enabled = screen != "home") { screen = "home" }
                    when (screen) {
                        "settings" -> SettingsScreen(onDone = { screen = "home" })
                        else -> HomeScreen(resumeTick, onSettings = { screen = "settings" })
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick++
    }
}

object Perms {
    fun hasMic(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun hasNotifications(c: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun hasOverlay(c: Context) = Settings.canDrawOverlays(c)

    fun ignoresBattery(c: Context) =
        (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(c.packageName)

    val runtime: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        else arrayOf(Manifest.permission.RECORD_AUDIO)
}

// ---------------------------------------------------------------- Home

@SuppressLint("BatteryLife")
@Composable
fun HomeScreen(tick: Int, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val status by JarvisState.status.collectAsState()
    val level by JarvisState.level.collectAsState()
    val log by JarvisState.log.collectAsState()
    val error by JarvisState.error.collectAsState()

    var permTick by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val t = tick + permTick
    val mic = remember(t) { Perms.hasMic(ctx) && Perms.hasNotifications(ctx) }
    val overlay = remember(t) { Perms.hasOverlay(ctx) }
    val battery = remember(t) { Perms.ignoresBattery(ctx) }
    val on = status != JarvisState.Status.OFF

    Column(
        Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(12.dp))
        Orb(
            status, level,
            Modifier.size(270.dp).clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null
            ) { if (on) JarvisState.requestManual() }
        )
        Text("J A R V I S", color = Cyan, fontSize = 30.sp, fontWeight = FontWeight.Light, letterSpacing = 6.sp)
        Text(
            when (status) {
                JarvisState.Status.OFF -> "ASLEEP"
                JarvisState.Status.LISTENING -> "LISTENING FOR \"JARVIS\""
                JarvisState.Status.HEARING -> "I'M LISTENING, SIR"
                JarvisState.Status.THINKING -> "THINKING"
                JarvisState.Status.SPEAKING -> "SPEAKING"
            },
            color = Gray, fontSize = 12.sp, letterSpacing = 3.sp
        )
        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = Color(0xFFFF7070), fontSize = 14.sp)
        }

        // One-time setup checklist
        if (!mic || !overlay || !battery) {
            Spacer(Modifier.height(16.dp))
            Text("Setup", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth())
            SetupItem("1. Allow microphone & notifications", mic) { launcher.launch(Perms.runtime) }
            SetupItem("2. Allow \"Display over other apps\" (for alarms & opening apps)", overlay) {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }
            SetupItem("3. Let Jarvis run in the background", battery) {
                ctx.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                when {
                    on -> { prefs.enabled = false; JarvisService.stop(ctx) }
                    !Perms.hasMic(ctx) -> launcher.launch(Perms.runtime)
                    else -> {
                        JarvisState.error.value = null
                        prefs.enabled = true
                        JarvisService.start(ctx)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (on) Panel else Cyan, contentColor = if (on) Cyan else Color.Black)
        ) { Text(if (on) "Put Jarvis to sleep" else "Wake Jarvis", fontSize = 16.sp) }

        OutlinedButton(onClick = onSettings, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Settings") }

        if (on) {
            Text(
                "Say \"Jarvis\", wait for the beep, then talk. Or tap the orb.",
                color = Gray, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp)
            )
        }

        Spacer(Modifier.height(16.dp))
        log.forEach { line ->
            val (label, color) = when (line.who) {
                "you" -> "You" to Color.White
                "jarvis" -> "Jarvis" to Cyan
                else -> "•" to Gray
            }
            Text(
                "$label: ${line.text}", color = color,
                fontSize = if (line.who == "system") 12.sp else 15.sp,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun SetupItem(label: String, done: Boolean, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().padding(top = 8.dp).clickable(enabled = !done) { onClick() },
        colors = CardDefaults.cardColors(containerColor = Panel),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (done) "✓" else "○", color = if (done) Cyan else Gray, fontSize = 18.sp)
            Spacer(Modifier.size(12.dp))
            Text(label, color = if (done) Gray else Color.White, fontSize = 14.sp)
        }
    }
}

// ---------------------------------------------------------------- Settings

@Composable
fun SettingsScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var name by remember { mutableStateOf(prefs.userName) }
    var groq by remember { mutableStateOf(prefs.groqKey) }
    var groqModel by remember { mutableStateOf(prefs.groqModel) }
    var eleven by remember { mutableStateOf(prefs.elevenKey) }
    var voice by remember { mutableStateOf(prefs.elevenVoiceId) }
    var elevenModel by remember { mutableStateOf(prefs.elevenModel) }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        Text("Settings", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))

        Field("Your name", name) { name = it }

        Hint("Jarvis works with no keys: alarms, timers, opening apps, time, battery and remembering things all run free on your phone.")

        Section("Smarter answers (Groq, optional, free)")
        Field("Groq API key", groq, secret = true) { groq = it }
        Hint("Lets Jarvis answer any question and understand Hebrew. Free at console.groq.com/keys → Create API Key.")
        Field("Groq model", groqModel) { groqModel = it }

        Section("Voice (ElevenLabs, optional)")
        Field("ElevenLabs API key", eleven, secret = true) { eleven = it }
        Hint("elevenlabs.io → Developers → API Keys. Leave empty to use the phone's built-in voice.")
        Field("Voice ID", voice) { voice = it }
        Hint("Pick a voice in ElevenLabs → Voices, add it to My Voices, then copy its ID here.")
        Field("Voice model", elevenModel) { elevenModel = it }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                prefs.userName = name
                prefs.groqKey = groq
                prefs.groqModel = groqModel
                prefs.elevenKey = eleven
                prefs.elevenVoiceId = voice
                prefs.elevenModel = elevenModel
                JarvisState.error.value = null
                if (JarvisState.status.value != JarvisState.Status.OFF) JarvisService.restart(ctx)
                onDone()
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)
        ) { Text("Save") }
        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Cancel", color = Gray) }
    }
}

@Composable
private fun Section(title: String) {
    Text(
        title.uppercase(), color = Cyan, fontSize = 12.sp, letterSpacing = 2.sp,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp)
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Gray, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun Field(label: String, value: String, secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    )
}
