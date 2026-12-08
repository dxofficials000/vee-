package com.vee.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

// ---------------------------------------------------------------------------
// Keyword storage: only a salted hash is saved on the phone, never the word.
// ---------------------------------------------------------------------------
object GuardStore {
    private fun prefs(c: Context) =
        c.getSharedPreferences("vee_guard", Context.MODE_PRIVATE)

    private fun hash(word: String, salt: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest((salt + word.trim().lowercase()).toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun isSet(c: Context) = prefs(c).getString("hash", null) != null

    fun setKeyword(c: Context, word: String) {
        val salt = UUID.randomUUID().toString()
        prefs(c).edit()
            .putString("salt", salt)
            .putString("hash", hash(word, salt))
            .putBoolean("enabled", true)
            .apply()
    }

    fun matches(c: Context, word: String): Boolean {
        val p = prefs(c)
        val salt = p.getString("salt", null) ?: return false
        val stored = p.getString("hash", null) ?: return false
        return MessageDigest.isEqual(stored.toByteArray(), hash(word, salt).toByteArray())
    }

    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", true)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("enabled", on).apply()
    }

    private fun clean(sender: String) = sender.replace(Regex("\\s"), "")

    fun isBlocked(c: Context, sender: String): Boolean {
        val until = prefs(c).getLong("block_" + clean(sender), 0L)
        return System.currentTimeMillis() < until
    }

    fun recordWrongTry(c: Context, sender: String) {
        val p = prefs(c)
        val key = "tries_" + clean(sender)
        val n = p.getInt(key, 0) + 1
        if (n >= 5) {
            p.edit()
                .putInt(key, 0)
                .putLong("block_" + clean(sender), System.currentTimeMillis() + 24L * 60 * 60 * 1000)
                .apply()
        } else {
            p.edit().putInt(key, n).apply()
        }
    }

    fun clearTries(c: Context, sender: String) {
        prefs(c).edit().putInt("tries_" + clean(sender), 0).apply()
    }
}

// ---------------------------------------------------------------------------
// Receives every incoming SMS. Silent unless the first word is the keyword.
// ---------------------------------------------------------------------------
class GuardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (msgs.isEmpty()) return
        val sender = msgs[0].originatingAddress ?: return
        val body = msgs.joinToString("") { it.messageBody ?: "" }.trim()

        if (!GuardStore.isEnabled(context) || !GuardStore.isSet(context)) return

        val parts = body.split(Regex("\\s+"))
        val first = parts.firstOrNull() ?: return
        // Ordinary texts are ignored. Only texts starting with "vee" count as attempts.
        if (!first.startsWith("vee", ignoreCase = true)) return
        if (GuardStore.isBlocked(context, sender)) return
        if (!GuardStore.matches(context, first)) {
            GuardStore.recordWrongTry(context, sender)
            return
        }
        GuardStore.clearTries(context, sender)

        val command = parts.drop(1).joinToString(" ").lowercase().trim()
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                GuardActions.run(app, sender, command)
            } catch (_: Throwable) {
            } finally {
                pending.finish()
            }
        }.start()
    }
}

// ---------------------------------------------------------------------------
// The actions Vee can perform when she gets a valid command.
// ---------------------------------------------------------------------------
object GuardActions {
    fun run(c: Context, sender: String, cmd: String) {
        when {
            cmd.startsWith("locate") || cmd.startsWith("where") -> locate(c, sender)
            cmd == "torch on" || cmd == "flash on" -> reply(c, sender, torch(c, true))
            cmd == "torch off" || cmd == "flash off" -> reply(c, sender, torch(c, false))
            cmd.startsWith("ring") -> reply(c, sender, ring(c))
            cmd == "stop" -> {
                GuardRinger.stop(c)
                c.stopService(Intent(c, GuardService::class.java))
                reply(c, sender, "Ringing stopped.")
            }
            cmd.startsWith("lock") -> reply(c, sender, lock(c))
            cmd.startsWith("status") -> reply(c, sender, status(c))
            cmd.startsWith("wifi") || cmd.startsWith("data") ->
                reply(c, sender, "Android doesn't let apps switch Wi-Fi or mobile data. Text 'status' to see their state.")
            else -> reply(
                c, sender,
                "Vee Guard commands after your keyword: locate, ring, stop, torch on, torch off, lock, status."
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun smsManager(c: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java)
        else SmsManager.getDefault()

    fun reply(c: Context, to: String, text: String) {
        try {
            val sms = smsManager(c)
            val parts = sms.divideMessage(text)
            sms.sendMultipartTextMessage(to, null, parts, null, null)
        } catch (_: Throwable) {
        }
    }

    private fun battery(c: Context): Int {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        return if (level < 0 || scale <= 0) -1 else level * 100 / scale
    }

    private fun torch(c: Context, on: Boolean): String {
        return try {
            val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "This phone has no torch I can reach."
            cm.setTorchMode(id, on)
            if (on) "Torch is on." else "Torch is off."
        } catch (_: Throwable) {
            "I couldn't switch the torch."
        }
    }

    private fun lock(c: Context): String {
        return try {
            val dpm = c.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(c, VeeAdminReceiver::class.java)
            if (dpm.isAdminActive(admin)) {
                dpm.lockNow()
                "Phone locked."
            } else {
                "I can't lock yet. Open Vee, Guard setup, and turn on Device admin."
            }
        } catch (_: Throwable) {
            "I couldn't lock the phone."
        }
    }

    private fun ring(c: Context): String {
        return try {
            ContextCompat.startForegroundService(
                c, Intent(c, GuardService::class.java).setAction(GuardService.ACTION_RING)
            )
            "Ringing at full volume. Text 'stop' to silence."
        } catch (_: Throwable) {
            try {
                GuardRinger.start(c)
                "Ringing in limited mode. Text 'stop' to silence."
            } catch (_: Throwable) {
                "I couldn't start the ring."
            }
        }
    }

    private fun status(c: Context): String {
        val wifiOn = try {
            (c.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled
        } catch (_: Throwable) {
            false
        }
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val net = when {
            caps == null -> "no internet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "on Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "on mobile data"
            else -> "connected"
        }
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = try { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (_: Throwable) { false }
        return "Vee status: battery ${battery(c)}%. Wi-Fi ${if (wifiOn) "on" else "off"}. " +
            "Internet: $net. GPS ${if (gps) "on" else "off"}."
    }

    private fun locate(c: Context, sender: String) {
        val fine = ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) {
            reply(c, sender, "I need location permission. Open Vee, Guard setup.")
            return
        }
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = freshLocation(lm) ?: bestLastKnown(lm)
        if (loc == null) {
            reply(c, sender, "I couldn't get a location fix. Location may be switched off.")
            return
        }
        val ageMin = ((System.currentTimeMillis() - loc.time) / 60000).coerceAtLeast(0)
        reply(
            c, sender,
            "Vee here. https://maps.google.com/?q=${loc.latitude},${loc.longitude} " +
                "(accuracy ${loc.accuracy.toInt()}m, ${ageMin} min old). Battery ${battery(c)}%."
        )
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun freshLocation(lm: LocationManager): Location? {
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return null
        }
        val latch = CountDownLatch(1)
        var result: Location? = null
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, Executor { r -> r.run() }) { l ->
                    result = l
                    latch.countDown()
                }
            } else {
                lm.requestSingleUpdate(provider, object : LocationListener {
                    override fun onLocationChanged(l: Location) {
                        result = l
                        latch.countDown()
                    }
                    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                }, Looper.getMainLooper())
            }
            latch.await(25, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        }
        return result
    }

    @Suppress("MissingPermission")
    private fun bestLastKnown(lm: LocationManager): Location? {
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            try {
                val l = lm.getLastKnownLocation(p) ?: continue
                val b = best
                if (b == null || l.time > b.time) best = l
            } catch (_: Throwable) {
            }
        }
        return best
    }
}

// ---------------------------------------------------------------------------
// Plays a loud alarm sound so the phone can be found.
// ---------------------------------------------------------------------------
object GuardRinger {
    private var player: MediaPlayer? = null
    private var savedVolume = -1

    @Synchronized
    fun start(c: Context) {
        stop(c)
        val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val mp = MediaPlayer()
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        mp.setDataSource(c, uri)
        mp.isLooping = true
        mp.prepare()
        mp.start()
        player = mp
        // Safety: stops by itself after 5 minutes
        Handler(Looper.getMainLooper()).postDelayed({ stop(c) }, 5 * 60 * 1000L)
    }

    @Synchronized
    fun stop(c: Context) {
        player?.let {
            try { it.stop() } catch (_: Throwable) {}
            it.release()
        }
        player = null
        if (savedVolume >= 0) {
            try {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0)
            } catch (_: Throwable) {}
            savedVolume = -1
        }
    }
}

// Keeps the ringing alive after the SMS has been handled.
class GuardService : Service() {
    companion object {
        const val ACTION_RING = "com.vee.assistant.RING"
        const val CHANNEL = "vee_guard"
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Vee Guard", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, CHANNEL)
            .setContentTitle("Vee Guard")
            .setContentText("Ringing so you can find your phone")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(77, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(77, notif)
        }
        try {
            GuardRinger.start(this)
        } catch (_: Throwable) {
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        GuardRinger.stop(this)
        super.onDestroy()
    }
}

// Lets Vee lock the screen once you switch on Device admin.
class VeeAdminReceiver : DeviceAdminReceiver()
