package com.vee.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BrainReply(val reply: String, val mood: String)

// Everything Vee remembers lives only on this phone.
object BrainStore {
    const val BRAIN_URL = "https://vee-brain.dxofficials000.workers.dev"

    private fun prefs(c: Context) =
        c.getSharedPreferences("vee_brain", Context.MODE_PRIVATE)

    fun getSecret(c: Context): String = prefs(c).getString("secret", "") ?: ""

    fun setSecret(c: Context, s: String) {
        prefs(c).edit().putString("secret", s.trim()).apply()
    }

    fun hasSecret(c: Context) = getSecret(c).isNotEmpty()

    fun getMemory(c: Context): MutableList<String> {
        val raw = prefs(c).getString("memory", null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) out.add(s)
            }
            out
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun saveMemory(c: Context, list: List<String>) {
        prefs(c).edit().putString("memory", JSONArray(list).toString()).apply()
    }

    fun applyMemory(c: Context, remember: List<String>, forget: List<String>) {
        if (remember.isEmpty() && forget.isEmpty()) return
        val mem = getMemory(c)
        for (f in forget) {
            val key = f.trim().lowercase()
            if (key.length < 3) continue
            mem.removeAll { m ->
                val low = m.lowercase()
                low.contains(key) || key.contains(low)
            }
        }
        for (r in remember) {
            val clean = r.trim()
            if (clean.isEmpty()) continue
            if (mem.none { it.equals(clean, ignoreCase = true) }) mem.add(clean)
        }
        while (mem.size > 100) mem.removeAt(0)
        saveMemory(c, mem)
    }

    fun clearMemory(c: Context) {
        prefs(c).edit().remove("memory").remove("history").apply()
    }

    fun getHistory(c: Context): List<Pair<String, String>> {
        val raw = prefs(c).getString("history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Pair(o.optString("role"), o.optString("text")))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addTurn(c: Context, role: String, text: String) {
        val list = getHistory(c).toMutableList()
        list.add(Pair(role, text.take(1500)))
        val arr = JSONArray()
        for (t in list.takeLast(40)) {
            arr.put(JSONObject().put("role", t.first).put("text", t.second))
        }
        prefs(c).edit().putString("history", arr.toString()).apply()
    }
}

object Brain {
    private fun toList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    // Blocking call: run it on a background thread, never the main thread.
    fun chat(c: Context, message: String): BrainReply {
        val secret = BrainStore.getSecret(c)
        if (secret.isEmpty()) {
            throw Exception("No brain password saved yet. Open the gear icon and save it.")
        }

        val body = JSONObject()
        body.put("message", message)

        val hist = JSONArray()
        for (t in BrainStore.getHistory(c)) {
            hist.put(JSONObject().put("role", t.first).put("text", t.second))
        }
        body.put("history", hist)

        val mem = JSONArray()
        for (m in BrainStore.getMemory(c)) mem.put(m)
        body.put("memory", mem)

        body.put(
            "localTime",
            SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.getDefault()).format(Date())
        )

        val conn = URL(BrainStore.BRAIN_URL + "/chat").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 40000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("X-Vee-Secret", secret)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            if (code == 401) {
                throw Exception("The brain rejected my password. Save it again in the gear screen.")
            }
            if (code !in 200..299) {
                val msg = try { JSONObject(text).optString("error", "") } catch (_: Exception) { "" }
                throw Exception(if (msg.isNotEmpty()) msg.take(200) else "Brain error ($code).")
            }

            val json = JSONObject(text)
            val reply = json.optString("reply", "").trim()
            if (reply.isEmpty()) throw Exception("The brain sent an empty reply.")
            val mood = json.optString("mood", "neutral")

            BrainStore.addTurn(c, "user", message)
            BrainStore.addTurn(c, "vee", reply)
            BrainStore.applyMemory(
                c,
                toList(json.optJSONArray("remember")),
                toList(json.optJSONArray("forget"))
            )
            return BrainReply(reply, mood)
        } finally {
            conn.disconnect()
        }
    }
}
