package com.example.opendash.dash.power

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** All calls on Main. No polling when disconnected, no separate wake locks or services.
 * The battery percentage is device-wide; this is NOT per-app Android power attribution. */
class BatteryTrialMonitor(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("battery_trials", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(BatteryTrialState(history = load()))
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var profile: TrialProfile? = null
    private var start: BatterySample? = null
    private var startedAt = 0L

    private fun sample(): BatterySample? = runCatching {
        val intent = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return@runCatching null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE,-1)
        if (level < 0 || scale <= 0 || level > scale) return@runCatching null
        BatterySample(100.0*level/scale, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) != 0 ||
            intent.getIntExtra(BatteryManager.EXTRA_STATUS,-1) == BatteryManager.BATTERY_STATUS_CHARGING)
    }.getOrNull()

    fun begin(next: TrialProfile) {
        if (profile == next && job?.isActive == true) return
        finish()
        profile = next
        _state.value = BatteryTrialState(profile = next, status = "Iniciando medição…", history = _state.value.history)
        job = scope.launch {
            while (isActive) {
                read()
                delay(60_000L)
            }
        }
    }

    private fun read() {
        val p = profile ?: return
        val now = SystemClock.elapsedRealtime()
        val s = sample()
        if (s == null || s.plugged) {
            // Charging or missing data invalidates the current interval.
            start = null
            _state.value = BatteryTrialState(profile=p, history=_state.value.history,
                status=if(s?.plugged==true) "Pausado: celular conectado ao carregador." else "Nível de bateria indisponível.")
            return
        }
        val initial = start
        if (initial == null || s.percent > initial.percent) {
            start = s; startedAt = now
            _state.value = BatteryTrialState(profile=p, history=_state.value.history,
                status="Medindo… mínimo de 10 minutos.")
            return
        }
        val duration = now-startedAt
        val trial = BatteryTrial.measure(p, initial,s,duration)
        _state.value = BatteryTrialState(profile=p, elapsedMinutes=(duration/60_000L).toInt(),
            current=trial, history=_state.value.history,
            status=if(trial==null) "Medindo… mínimo de 10 minutos." else if(duration < 1_800_000L) "Estimativa preliminar; prefira 30 minutos ou mais." else "Média desde o início deste teste.")
    }

    fun finish() {
        job?.cancel(); job = null
        val p=profile
        val initial=start
        val end=if(initial!=null) sample() else null
        val trial=if(p!=null && initial!=null && end!=null)
            BatteryTrial.measure(p,initial,end,SystemClock.elapsedRealtime()-startedAt,System.currentTimeMillis()) else null
        val history=if(trial!=null) (listOf(trial)+_state.value.history).take(20) else _state.value.history
        if(trial!=null) save(history)
        profile=null; start=null
        _state.value=BatteryTrialState(history=history)
    }

    fun resetCurrent() {
        val p=profile ?: return
        finish()
        begin(p)
    }

    fun clearHistory() {
        prefs.edit().remove("history").apply()
        _state.value=_state.value.copy(history=emptyList())
    }

    private fun load(): List<BatteryTrial> = runCatching {
        val a=JSONArray(prefs.getString("history","[]") ?: "[]")
        (0 until minOf(a.length(),20)).mapNotNull { i ->
            val o=a.optJSONObject(i) ?: return@mapNotNull null
            val rate=o.optDouble("rate"); val mins=o.optDouble("minutes")
            if (!rate.isFinite() || rate < 0 || !mins.isFinite() || mins < 10) return@mapNotNull null
            BatteryTrial(TrialProfile(o.getInt("fps"),o.getInt("idle"),o.getBoolean("adaptive")),mins,rate,o.getLong("ended"))
        }
    }.getOrDefault(emptyList())

    private fun save(items: List<BatteryTrial>) {
        val a=JSONArray()
        items.forEach { t -> a.put(JSONObject().put("fps",t.profile.fps).put("idle",t.profile.idleSeconds)
            .put("adaptive",t.profile.adaptive).put("minutes",t.minutes).put("rate",t.percentPerHour).put("ended",t.endedAt)) }
        prefs.edit().putString("history",a.toString()).apply()
    }
}
