package com.vee.assistant

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var tick by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Crash reporter: saves the error so it can be shown on the next launch
        val prefs = getSharedPreferences("crash", MODE_PRIVATE)
        val lastCrash = prefs.getString("trace", null)
        Thread.setDefaultUncaughtExceptionHandler { _, e ->
            prefs.edit().putString("trace", android.util.Log.getStackTraceString(e)).commit()
            android.os.Process.killProcess(android.os.Process.myPid())
        }

        super.onCreate(savedInstanceState)

        if (lastCrash != null) {
            prefs.edit().remove("trace").apply()
            val tv = android.widget.TextView(this)
            tv.text = lastCrash
            tv.textSize = 11f
            tv.setPadding(24, 64, 24, 24)
            tv.setTextIsSelectable(true)
            val sv = android.widget.ScrollView(this)
            sv.addView(tv)
            setContentView(sv)
            return
        }

        tts = TextToSpeech(this, this)
        setContent {
            var showGuard by remember { mutableStateOf(false) }
            if (showGuard) {
                BackHandler { showGuard = false }
                GuardSetupScreen(tick = tick, onBack = { showGuard = false })
            } else {
                VeeScreen(
                    onSpeak = { say(it) },
                    onCommand = { handleCommand(it) },
                    hasMicPermission = { ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED },
                    requestMic = { requestMicPermission() },
                    onOpenGuard = { showGuard = true }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tick++
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts?.language = Locale.getDefault()
    }

    private fun say(message: String) {
        tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "vee_reply")
    }

    private fun handleCommand(raw: String): String {
        val command = raw.lowercase(Locale.getDefault()).trim()
        val result = when {
            command.contains("open settings") || command == "settings" -> {
                startActivity(Intent(Settings.ACTION_SETTINGS)); "Opening Settings."
            }
            command.contains("open camera") || command == "camera" -> {
                launchIntent(Intent("android.media.action.IMAGE_CAPTURE"), "I couldn't open the camera app.")
                "Opening Camera."
            }
            command.contains("open youtube") -> openPackage("com.google.android.youtube", "I couldn't find YouTube.")
            command.contains("open whatsapp") -> openPackage("com.whatsapp", "I couldn't find WhatsApp.")
            command.contains("open chrome") -> openPackage("com.android.chrome", "I couldn't find Chrome.")
            command.contains("volume up") || command.contains("increase volume") -> {
                (getSystemService(AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Increasing media volume."
            }
            command.contains("volume down") || command.contains("decrease volume") -> {
                (getSystemService(AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Decreasing media volume."
            }
            command.contains("what time") || command == "time" -> "The time is " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            command.contains("what date") || command == "date" -> "Today is " + SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date())
            command.contains("search for ") -> {
                val query = raw.split(Regex("(?i)search for "), limit = 2).last().trim()
                val i = Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", query)
                launchIntent(i, "I couldn't open web search.")
                "Searching the web for $query."
            }
            command.contains("hello") || command.contains("hi vee") -> "Hello. I'm Vee, your personal phone assistant. What can I do for you?"
            command.contains("who are you") -> "I'm Vee, your AI phone assistant. I'm here to help with supported tasks on this device."
            else -> "I heard: $raw. I don't have an action for that yet. Try open WhatsApp, open Settings, volume up, or ask for the time."
        }
        say(result)
        return result
    }

    private fun openPackage(packageName: String, failure: String): String {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        return if (launch != null) {
            startActivity(launch)
            when (packageName) {
                "com.whatsapp" -> "Opening WhatsApp."
                "com.google.android.youtube" -> "Opening YouTube."
                else -> "Opening Chrome."
            }
        } else failure
    }

    private fun launchIntent(intent: Intent, failure: String) {
        try { startActivity(intent) } catch (_: Exception) { say(failure) }
    }

    private fun requestMicPermission() {
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 101)
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@Composable
fun VeeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF79D9FF),
            secondary = Color(0xFFB49BFF),
            background = Color(0xFF080D1C),
            surface = Color(0xFF14213D)
        ),
        content = content
    )
}

@Composable
fun VeeScreen(
    onSpeak: (String) -> Unit,
    onCommand: (String) -> String,
    hasMicPermission: () -> Boolean,
    requestMic: () -> Unit,
    onOpenGuard: () -> Unit
) {
    var heard by remember { mutableStateOf("Your assistant is ready.") }
    var reply by remember { mutableStateOf("I'm Vee. Tell me what you need.") }
    var listening by remember { mutableStateOf(false) }
    val pulse = rememberInfiniteTransition(label = "pulse")
    val pulseScale by pulse.animateFloat(
        initialValue = 1f, targetValue = 1.12f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulseScale"
    )

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        listening = false
        val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!spoken.isNullOrBlank()) {
            heard = spoken
            reply = onCommand(spoken)
        } else {
            reply = "I didn't catch that. Please try again."
            onSpeak(reply)
        }
    }

    fun startListening() {
        if (!hasMicPermission()) {
            requestMic()
            reply = "Please allow microphone access, then tap the microphone again."
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Vee")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            listening = true
            speechLauncher.launch(intent)
        } catch (_: Exception) {
            listening = false
            reply = "Speech recognition isn't available on this phone."
            onSpeak(reply)
        }
    }

    val bg = Brush.verticalGradient(listOf(Color(0xFF080D1C), Color(0xFF101B35), Color(0xFF080D1C)))
    VeeTheme {
        Box(Modifier.fillMaxSize().background(bg)) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("VEE", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
                        Text("PERSONAL AI", color = Color(0xFF79D9FF), fontSize = 10.sp, letterSpacing = 3.sp)
                    }
                    IconButton(onClick = onOpenGuard) {
                        Icon(Icons.Default.Settings, contentDescription = "Guard settings", tint = Color(0xFF9BB6D8))
                    }
                }
                Spacer(Modifier.height(52.dp))
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(260.dp)) {
                    Box(Modifier.size(238.dp).scale(pulseScale).border(1.dp, Color(0x5579D9FF), CircleShape))
                    Image(
                        painter = painterResource(id = R.drawable.vee_avatar),
                        contentDescription = "Vee, your holographic AI assistant",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit
                    )
                }
                Spacer(Modifier.height(24.dp))
                Text(if (listening) "LISTENING..." else "ONLINE", color = Color(0xFF79D9FF), letterSpacing = 3.sp, fontSize = 12.sp)
                Spacer(Modifier.height(30.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xCC14213D)),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(18.dp)) {
                        Text("YOU SAID", color = Color(0xFF8CA7CB), fontSize = 10.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(6.dp))
                        Text(heard, color = Color.White, fontSize = 15.sp)
                        Spacer(Modifier.height(16.dp))
                        Text("VEE", color = Color(0xFF79D9FF), fontSize = 10.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(6.dp))
                        Text(reply, color = Color(0xFFE2ECFF), fontSize = 15.sp)
                    }
                }
                Spacer(Modifier.height(26.dp))
                Button(
                    onClick = { startListening() },
                    modifier = Modifier.size(82.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF258DBA))
                ) {
                    Icon(Icons.Default.Mic, contentDescription = "Talk to Vee", modifier = Modifier.size(34.dp), tint = Color.White)
                }
                Spacer(Modifier.height(12.dp))
                Text("TAP TO SPEAK", color = Color(0xFF9BB6D8), fontSize = 10.sp, letterSpacing = 2.sp)
                Spacer(Modifier.weight(1f))
                Text("Vee can only perform actions allowed by Android.", color = Color(0xFF7086A8), fontSize = 10.sp)
            }
        }
    }
}

@Composable
fun GuardStatusRow(label: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ok) "✓" else "✗",
            color = if (ok) Color(0xFF6CE59A) else Color(0xFFFF7A7A),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(12.dp))
        Text(label, color = Color(0xFFE2ECFF), fontSize = 14.sp)
    }
}

@Composable
fun GuardSetupScreen(tick: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableStateOf(0) }
    var keyword by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(GuardStore.isEnabled(context)) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    val adminLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }

    fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    val stamp = tick + refresh
    val adminComponent = ComponentName(context, VeeAdminReceiver::class.java)
    val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    val keywordOk = remember(stamp) { GuardStore.isSet(context) }
    val smsOk = remember(stamp) { has(Manifest.permission.RECEIVE_SMS) && has(Manifest.permission.SEND_SMS) }
    val locationOk = remember(stamp) { has(Manifest.permission.ACCESS_FINE_LOCATION) }
    val bgOk = remember(stamp) {
        if (Build.VERSION.SDK_INT >= 29) has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else true
    }
    val adminOk = dpm.isAdminActive(adminComponent)

    val bg = Brush.verticalGradient(listOf(Color(0xFF080D1C), Color(0xFF101B35), Color(0xFF080D1C)))
    VeeTheme {
        Box(Modifier.fillMaxSize().background(bg)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 12.dp)
            ) {
                TextButton(onClick = onBack) { Text("← Back", color = Color(0xFF79D9FF)) }
                Text("VEE GUARD", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Text your phone from any number to find it, ring it or lock it. The text must start with your secret keyword.",
                    color = Color(0xFF9BB6D8), fontSize = 13.sp
                )
                Spacer(Modifier.height(18.dp))

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xCC14213D)),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("STATUS", color = Color(0xFF8CA7CB), fontSize = 10.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(6.dp))
                        GuardStatusRow("Secret keyword saved", keywordOk)
                        GuardStatusRow("SMS permission", smsOk)
                        GuardStatusRow("Location permission", locationOk)
                        GuardStatusRow("Location 'all the time'", bgOk)
                        GuardStatusRow("Device admin (lock screen)", adminOk)
                    }
                }

                Spacer(Modifier.height(18.dp))
                Text("1. SECRET KEYWORD", color = Color(0xFF8CA7CB), fontSize = 10.sp, letterSpacing = 2.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    "One word, no spaces, starts with vee- and at least 12 characters. Only a scrambled copy is stored on this phone.",
                    color = Color(0xFF9BB6D8), fontSize = 12.sp
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text("New secret keyword") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val kw = keyword.trim()
                        message = when {
                            kw.contains(Regex("\\s")) -> "No spaces allowed. Use one single word."
                            !kw.startsWith("vee-", ignoreCase = true) -> "It must start with vee-"
                            kw.length < 12 -> "Too short. Use at least 12 characters."
                            else -> {
                                GuardStore.setKeyword(context, kw)
                                keyword = ""
                                refresh++
                                "Keyword saved. Remember it, I can't show it again."
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save keyword") }
                if (message.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(message, color = Color(0xFFFFD27A), fontSize = 12.sp)
                }

                Spacer(Modifier.height(20.dp))
                Text("2. PERMISSIONS (do these in order)", color = Color(0xFF8CA7CB), fontSize = 10.sp, letterSpacing = 2.sp)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val list = mutableListOf(
                            Manifest.permission.RECEIVE_SMS,
                            Manifest.permission.SEND_SMS,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.RECORD_AUDIO
                        )
                        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
                        permLauncher.launch(list.toTypedArray())
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("A. Allow SMS, location, mic") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        if (!locationOk) {
                            message = "Do step A first."
                        } else if (Build.VERSION.SDK_INT >= 29) {
                            bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("B. Allow location all the time") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent)
                            .putExtra(
                                DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                "Lets Vee lock your screen when you send your secret text."
                            )
                        try { adminLauncher.launch(i) } catch (_: Exception) { message = "Couldn't open Device admin." }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("C. Turn on Device admin (lock)") }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        } catch (_: Exception) {
                            message = "Couldn't open battery settings."
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("D. Stop battery saver killing Vee") }

                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Guard is switched", color = Color.White, fontSize = 14.sp)
                        Text(if (enabled) "ON: listening for your keyword" else "OFF: ignoring all texts", color = Color(0xFF9BB6D8), fontSize = 12.sp)
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            GuardStore.setEnabled(context, it)
                        }
                    )
                }

                Spacer(Modifier.height(20.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xCC14213D)),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("TEXT FORMAT (from any phone)", color = Color(0xFF8CA7CB), fontSize = 10.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.height(6.dp))
                        Text("yourkeyword locate", color = Color.White, fontSize = 13.sp)
                        Text("yourkeyword ring  (then: yourkeyword stop)", color = Color.White, fontSize = 13.sp)
                        Text("yourkeyword torch on / torch off", color = Color.White, fontSize = 13.sp)
                        Text("yourkeyword lock", color = Color.White, fontSize = 13.sp)
                        Text("yourkeyword status", color = Color.White, fontSize = 13.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Wrong or missing keyword gets no reply. After 5 wrong tries a number is ignored for 24 hours.",
                            color = Color(0xFF9BB6D8), fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
