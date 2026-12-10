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
 *     "min_version": { "android": "0.18.44", "desktop": "1.2.68" } }
 *
 * - "available": false: the app shows [message] instead of itself and nothing plays.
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

    /** Asks again now (the screen's "Try again"). */
    fun recheck(device: String) { scope.launch { refresh(device) } }

    private fun refresh(device: String) {
        runCatching {
            // The minute in the address, so a switch doesn't wait on old copies kept along the way.
            val req = Request.Builder().url("$URL?m=${System.currentTimeMillis() / 60_000}").header("Cache-Control", "no-cache").build()
            YtRepo.http.newCall(req).execute().use { r ->
                when {
                    // No switch file at all: everything is on.
                    r.code == 404 -> set(true, DEFAULT_MESSAGE)
                    r.isSuccessful -> {
                        val o = JSONObject(r.body?.string() ?: return)
                        val msg = o.optString("message").trim().ifEmpty { DEFAULT_MESSAGE }
                        val min = o.optJSONObject("min_version")?.optString(device)?.trim().orEmpty()
                        val tooOld = min.isNotEmpty() && older(Updater.currentVersion(), min)
                        set(o.optBoolean("available", true) && !tooOld, msg)
                    }
                    // Anything else (no internet, GitHub busy): keep what it last heard.
                }
            }
        }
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
