// Glasswave · created by nonny dev. Original work; see AUTHORS.md.
package com.glasswave.player

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject

/**
 * Glasswave's service switch, controlled by nonny dev from one file in the GitHub repository
 * (service.json, on the main branch). Every copy reads it when it starts and every few minutes:
 *
 *   { "available": false, "message": "Service unavailable until further notice",
 *     "devices": { "android": true, "desktop": false },
 *     "min_version": { "android": "0.18.44", "desktop": "1.2.68" } }
 *
 * - "available": false: the app shows [message] instead of itself and nothing plays.
 * - "devices": the same, for phones ("android") or computers ("desktop") only (from 0.18.45 / 1.2.69).
 * - "min_version": copies older than this (for this kind of device) show [message] too, until updated.
 * - All optional; no file at all means everything is on.
 *
 * The last answer is kept, so a copy that was told "off" stays off without internet; a copy that
 * can't reach the file keeps going with what it last heard. Checking for updates still works while
 * it's off, so a fix can always get through.
 */
object ServiceStatus {
    private const val URL = "https://raw.githubusercontent.com/uronlynonny/Glasswave/main/service.json"
    const val DEFAULT_MESSAGE = "Service unavailable until further notice"

    /** False while the service is switched off (or this version is too old): show [message] instead of the app. */
    var available by mutableStateOf(true)
        private set
    var message by mutableStateOf(DEFAULT_MESSAGE)
        private set

    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false

    /** [device]: "android" or "desktop". [skip]: automated checks, which never read the switch. */
    fun init(context: Context, device: String, skip: Boolean = false) {
        if (started) return
        started = true
        if (skip) return
        val p = context.getSharedPreferences("service", 0)
        prefs = p
        available = p.getBoolean("available", true)
        message = p.getString("message", null) ?: DEFAULT_MESSAGE
        scope.launch {
            while (true) {
                refresh(device)
                delay(if (available) 10 * 60_000L else 2 * 60_000L)
            }
        }
    }

    /** Asks again now (the app was opened, or "Check for updates" on the notice). */
    fun recheck(device: String) { if (prefs != null) scope.launch { refresh(device) } }

    /**
     * Where the switch file is read from, tried in turn: some networks block one address (mobile
     * data often can't reach raw.githubusercontent.com), so the same file comes from GitHub's API
     * (which the update check already uses) and from a public mirror too.
     */
    private val sources = listOf(
        "$URL?m=%d" to null,
        "https://api.github.com/repos/uronlynonny/Glasswave/contents/service.json?ref=main" to "application/vnd.github.raw",
        "https://cdn.jsdelivr.net/gh/uronlynonny/Glasswave@main/service.json?m=%d" to null,
    )

    private fun refresh(device: String) {
        // The minute in the address, so a switch doesn't wait on old copies kept along the way.
        val minute = System.currentTimeMillis() / 60_000
        for ((address, accept) in sources) {
            val result = runCatching {
                val req = Request.Builder().url(address.replace("%d", minute.toString())).header("Cache-Control", "no-cache")
                    .apply { accept?.let { header("Accept", it) } }.build()
                YtRepo.http.newCall(req).execute().use { r ->
                    when {
                        // No switch file at all: everything is on.
                        r.code == 404 -> { set(true, DEFAULT_MESSAGE); true }
                        r.isSuccessful -> { apply(JSONObject(r.body?.string().orEmpty()), device); true }
                        else -> throw java.io.IOException("$address replied ${r.code}")
                    }
                }
            }
            if (result.getOrNull() == true) {
                prefs?.edit()?.putLong("last_ok", System.currentTimeMillis())?.remove("last_error")?.apply()
                return
            }
            result.exceptionOrNull()?.let { e ->
                android.util.Log.w("Glasswave", "Service switch: couldn't read ${address.substringBefore('?')}", e)
                prefs?.edit()?.putString("last_error", "${address.substringBefore('?')}: ${e.javaClass.simpleName} ${e.message.orEmpty()}".take(300))?.apply()
            }
        }
        // None answered (no internet): keep what it last heard.
    }

    private fun apply(o: JSONObject, device: String) {
        val msg = o.optString("message").trim().ifEmpty { DEFAULT_MESSAGE }
        // Phones and computers can be switched on and off on their own: "devices": {"android": false}.
        val deviceOn = o.optJSONObject("devices")?.takeIf { it.has(device) }?.optBoolean(device, true) ?: true
        val min = o.optJSONObject("min_version")?.optString(device)?.trim().orEmpty()
        val tooOld = min.isNotEmpty() && older(Updater.currentVersion(), min)
        set(o.optBoolean("available", true) && deviceOn && !tooOld, msg)
    }

    private fun set(on: Boolean, msg: String) {
        available = on
        message = msg
        prefs?.edit()?.putBoolean("available", on)?.putString("message", msg)?.apply()
    }

    private fun parts(v: String) = v.removePrefix("v").split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

    /** True when version [a] is older than [b]. */
    private fun older(a: String, b: String): Boolean {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d < 0
        }
        return false
    }
}

/**
 * What the app shows while the service is off: the message, and a way to update (so a new version
 * can still reach you). [onInstall] opens the downloaded update's installer.
 */
@Composable
fun ServiceOff(device: String, onInstall: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xFF040604)).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            BasicText("Glasswave", style = TextStyle(color = Color.White.copy(alpha = 0.55f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
            Spacer(Modifier.height(14.dp))
            BasicText(ServiceStatus.message, style = TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 30.sp))
            Spacer(Modifier.height(32.dp))
            val update = Updater.available
            val label = if (update != null) "Install update" else "Check for updates"
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.1f))
                    .pressable(0.95f) { if (update != null) onInstall() else { Updater.check(tell = true); ServiceStatus.recheck(device) } }
                    .padding(horizontal = 20.dp, vertical = 11.dp),
            ) { BasicText(label, style = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)) }
            Updater.status?.let {
                Spacer(Modifier.height(12.dp))
                BasicText(it, style = TextStyle(color = Color.White.copy(alpha = 0.55f), fontSize = 13.sp, textAlign = TextAlign.Center))
            }
        }
    }
}
