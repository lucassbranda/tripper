package com.example.opendash.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.opendash.data.DashWallpaperFit
import com.example.opendash.data.DashWallpaperKind
import com.example.opendash.data.DashWallpaperInfo
import com.example.opendash.data.DashWallpaperStore
import com.example.opendash.dash.DashKeepAliveService
import com.example.opendash.dash.DashSession
import com.example.opendash.dash.DashState
import com.example.opendash.dash.DashWifiManager
import com.example.opendash.dash.WifiConnStatus
import com.example.opendash.dash.map.LocationTracker
import com.example.opendash.dash.map.MapRenderer
import com.example.opendash.dash.map.MapTheme
import com.example.opendash.dash.map.Mercator
import com.example.opendash.dash.map.RadarRepository
import com.example.opendash.dash.map.RadarStatus
import com.example.opendash.dash.map.RadarLogic
import com.example.opendash.dash.map.RadarDisplay
import com.example.opendash.dash.map.RadarAlertStyle
import com.example.opendash.dash.map.TileProvider
import com.example.opendash.dash.nav.GeoPoint
import com.example.opendash.dash.nav.NavEngine
import com.example.opendash.dash.nav.Route
import com.example.opendash.dash.nav.Router
import com.example.opendash.dash.protocol.DashCommands
import com.example.opendash.dash.video.DashEncoder
import com.example.opendash.dash.video.FrameRateMode
import com.example.opendash.dash.video.FrameRatePolicy
import com.example.opendash.dash.video.DashIdleRenderer
import com.example.opendash.dash.video.NalProcessor
import com.example.opendash.dash.video.RtpPacketizer
import com.example.opendash.dash.video.PacedVideoQueue
import com.example.opendash.dash.video.VideoRtpClock
import com.example.opendash.dash.video.VideoSendCadence
import com.example.opendash.dash.video.FrameIntervalWindow
import com.example.opendash.dash.video.VideoDiagnostics
import com.example.opendash.media.CallController
import com.example.opendash.media.CallInfoProvider
import com.example.opendash.media.IncomingCall
import com.example.opendash.media.MediaInfoProvider
import com.example.opendash.util.DebugLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

enum class ConnStage { OFFLINE, WIFI, AUTH, STREAMING, ERROR }
enum class GpsStatus { GOOD, WEAK, LOST }

data class DashUiState(
    val stage: ConnStage = ConnStage.OFFLINE,
    val frameCount: Int = 0,
    val effectiveFps: Float = 0f,
    val decodedFps: Float = 0f,
    val navigationNotice: String? = null,
    val frameWorkMs: Float = 0f,
    val worstFrameMs: Long = 0L,
    val reducedMap: Boolean = false,
    val gpsAgeMs: Long? = null,
    val requestedFps: Int = 4,
    val idleSeconds: Int = 4,
    val adaptiveMotion: Boolean = false,
    val activeFps: Int = 0,
    val targetFps: Int = 0,
    val fpsNotice: String? = null,
    val nativeModeEnabled: Boolean = false,
    val nativeOnly: Boolean = false,
    val nativeDisplayMode: String = "Desconhecido",
    val projectionPaused: Boolean = false,
    val recalculating: Boolean = false,
    val lastButton: String? = null,
    val ssid: String = "",            // empty until a dash is discovered/paired (see DashConfig)
    val wifiPassword: String = "12345678",  // RE Tripper factory passphrase; rider-overridable
    val destinationName: String? = null,
    val errorMessage: String? = null,
    val lastDisconnectReason: String? = null,
    val disconnectCount: Int = 0,
    val lastAckAgeMs: Long? = null,
    val mapZoom: Int = 18,
    val initialZoom: Int = 18,
    val mapTheme: MapTheme = MapTheme.DARK,
    val mapDark: Boolean = true,
    val radarsEnabled: Boolean = true,
    val radarAuto: Boolean = true,
    val radarStatus: RadarStatus = RadarStatus(),
    val radarAlertStyle: RadarAlertStyle = RadarAlertStyle(),
    val videoDiagnostics: VideoDiagnostics = VideoDiagnostics(),
    val videoTestMode: Int = 0,
    val trialSeconds:Int=0,
    val trialReports:List<String> = emptyList(),
    val trialNotice:String="",
    val remainingKm: Double? = null,
    val etaMinutes: Int? = null,
    val maneuver: String? = null,
    val hasGps: Boolean = false,
    val gpsStatus: GpsStatus = GpsStatus.LOST,
    val hasRoute: Boolean = false,
    val offRoute: Boolean = false,
    val headingUp: Boolean = true,
    val followMode: Boolean = true,
    val thermal: String = "OK",
    // For the in-app Google Map view
    val riderLat: Double? = null,
    val riderLng: Double? = null,
    val riderBearing: Float = 0f,
    val destLatLng: Pair<Double, Double>? = null,
    val routePoints: List<GeoPoint> = emptyList(),
    val wallpaperPath: String? = null,
    val wallpaperKind: DashWallpaperKind? = null,
    val wallpaperFit: DashWallpaperFit = DashWallpaperFit.CROP,
    val wallpaperCropX: Float = 0f,
    val wallpaperCropY: Float = 0f,
    val wallpaperGalleryCount: Int = 0,
    val wallpaperGalleryIndex: Int = 0,
    val wallpaperSaving: Boolean = false,
    val wallpaperError: String? = null,
    val pendingPairingSsid: String? = null,
)

class DashViewModel(app: Application) : AndroidViewModel(app) {
    private val fpsPreferences = app.getSharedPreferences("navigation_performance", android.content.Context.MODE_PRIVATE)
    @Volatile private var selectedMode = FrameRateMode.fromFps(fpsPreferences.getInt("stable_max_fps", 8))
    private val initialZoomPreference = fpsPreferences.getInt("initial_map_zoom",18).coerceIn(11,20)
    private fun systemDark(): Boolean =
        (getApplication<Application>().resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val initialMapTheme = MapTheme.fromPreference(fpsPreferences.getString("map_theme",null))
    private val _ui = MutableStateFlow(DashUiState(requestedFps = selectedMode.maxFps,
        mapTheme = initialMapTheme, mapDark = initialMapTheme.isDark(systemDark()),
        initialZoom = initialZoomPreference, mapZoom = initialZoomPreference,
        radarsEnabled = fpsPreferences.getBoolean("radars_enabled",true),
        radarAuto = fpsPreferences.getBoolean("radar_auto",true),
        radarAlertStyle = RadarAlertStyle(fpsPreferences.getInt("radar_alert_size",100),
            fpsPreferences.getInt("radar_alert_x",50),fpsPreferences.getInt("radar_alert_y",90)).clamped(),
        adaptiveMotion = fpsPreferences.getBoolean("adaptive_motion", false),
        idleSeconds = fpsPreferences.getInt("idle_seconds",4).coerceIn(0,120),
        nativeModeEnabled = false, nativeOnly = false, reducedMap = fpsPreferences.getBoolean("reduced_map", false)))
    val ui = _ui.asStateFlow()
    private val batteryMonitor = com.example.opendash.dash.power.BatteryTrialMonitor(app,viewModelScope)
    val batteryTrials = batteryMonitor.state

    private val session     = DashSession(viewModelScope)
    private val wifiManager = DashWifiManager(app, viewModelScope)
    private val dashConfig  = com.example.opendash.dash.DashConfig.get(app)
    private val voice        = com.example.opendash.dash.nav.VoiceManager.get(app)
    private val repo         = com.example.opendash.data.SyncRepository.get(app)
    private val recorder     = com.example.opendash.data.RideRecorder()
    private val wallpaperStore = DashWallpaperStore(app)
    private val idleRenderer = DashIdleRenderer()
    private var recordJob: Job? = null
    private val tiles       = TileProvider(app, viewModelScope)
    private val location    = LocationTracker(app)
    private val mapRenderer = MapRenderer(tiles)
    private val radarRepository = RadarRepository(app,viewModelScope)
    @Volatile private var radarDisplay = RadarDisplay()
    private val powerManager = app.getSystemService(Application.POWER_SERVICE) as PowerManager
    private val mediaInfo = MediaInfoProvider(app)
    private val callController = CallController(app)

    private var streamJob: Job? = null
    private var mediaObserveJob: Job? = null

    private var userWantsConnection = false
    @Volatile private var reconnectAttempt = 0
    private var everStreamed = false

    // ── Navigation/map state read by the 4 fps frame loop ──
    @Volatile private var destLat: Double? = null
    @Volatile private var destLng: Double? = null
    @Volatile private var route: Route? = null
    @Volatile private var panX = 0f
    @Volatile private var panY = 0f
    @Volatile private var zoom = initialZoomPreference          // nav-level zoom on the dash (street-level default)
    @Volatile private var headingUp = true
    @Volatile private var followMode = true
    @Volatile private var lastManualPanAt = 0L

    // Smoothed camera — eased toward the latest GPS target every frame so the map
    // glides at 8 fps instead of jumping once per 1 Hz fix (the "cheap"/laggy feel).
    private var camLat = 0.0
    private var camLng = 0.0
    private var camHdg = 0f
    private var camInit = false
    private var lastTickNs = 0L          // for framerate-independent smoothing

    // Dead-reckoning: last GPS fix + its velocity, so the camera keeps gliding forward
    // between the 1 Hz fixes instead of easing to a stop (the "laggy" feel at speed).
    private val motion = com.example.opendash.dash.map.MotionInterpolator()
    private var lastTravelHeading = 0f
    private var lastThermalCheck = 0L
    private val navigationLock = Any()
    private var lastNavFix = Long.MIN_VALUE
    private var lastNavRoute: Route? = null
    private var lastNavGeneration = -1L
    private var cachedNav: NavState? = null
    private var arrivalFix = Long.MIN_VALUE
    private var arrivalCount = 0
    private var lastFixTime = 0L
    @Volatile private var gpsStatus = GpsStatus.LOST

    // Smoothed rider position shown on the dash frame (locked to the camera centre so the
    // marker stays put and the map slides under it). null = no GPS.
    @Volatile private var frameRiderLat: Double? = null
    @Volatile private var frameRiderLng: Double? = null
    @Volatile private var camMoving = false   // drives the dynamic frame rate

    // Stable ETA (Google-like): the raw estimate jitters with instantaneous speed, so we
    // smooth it and only recompute the absolute arrival clock occasionally — no per-frame churn.
    private var smoothEtaSec = 0.0
    @Volatile private var etaArrivalMs = 0L
    private var lastArrivalCalcMs = 0L

    // Off-route → reroute, debounced. Now feasible because the app keeps cellular
    // internet while bound to the dash (per-socket binding), so Router can run mid-ride.
    @Volatile private var offRouteSince = 0L
    @Volatile private var lastRerouteAt = 0L
    @Volatile private var rerouting = false

    // Map-matched rider position: snapped onto the route while on it (kills the GPS
    // lane/road jitter), raw GPS when genuinely off-route. Drives the marker + camera.
    @Volatile private var matchedLat: Double? = null
    @Volatile private var matchedLng: Double? = null

    // Frame cache (avoid the expensive redraw when nothing changed)
    private var lastPhoneUpdate = 0L
    private var preparedFrame: MapRenderer.Frame? = null
    @Volatile private var interactionUntil = 0L
    private var rerouteJob: Job? = null
    @Volatile private var navigationGeneration = 0L
    private val encodedFrames = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var sessionDistanceM = 0.0
    @Volatile private var sessionStartedAt = 0L
    @Volatile private var wallpaperFrameRevision = 0

    companion object {
        private const val MANUAL_IDLE_MS = 8_000L
        private const val FORCE_REDRAW_MS = 1_000L
        private const val SMOOTH_TAU = 0.10      // camera smoothing time constant (s)
        private const val FPS_MOVING = 4
        private const val FPS_IDLE = 2
        private const val BTN_CALL_ANSWER = 0x06
        private const val BTN_CALL_REJECT = 0x07
        // Official app v10.1.28: zoom in 13, zoom out 14, recenter 15.
        private const val BTN_MAP_ZOOM_IN = 0x13
        private const val BTN_MAP_ZOOM_OUT = 0x14
        private const val BTN_MAP_RECENTER = 0x15
        private const val BTN_NAV_STOP = 0x12
    }

    /** Project a lat/lng forward [distM] metres along [bearingDeg] (great-circle). */
    private fun project(lat: Double, lng: Double, bearingDeg: Double, distM: Double): Pair<Double, Double> {
        val r = 6_371_000.0
        val br = Math.toRadians(bearingDeg)
        val dr = distM / r
        val lat1 = Math.toRadians(lat); val lng1 = Math.toRadians(lng)
        val lat2 = Math.asin(Math.sin(lat1) * Math.cos(dr) + Math.cos(lat1) * Math.sin(dr) * Math.cos(br))
        val lng2 = lng1 + Math.atan2(
            Math.sin(br) * Math.sin(dr) * Math.cos(lat1),
            Math.cos(dr) - Math.sin(lat1) * Math.sin(lat2),
        )
        return Math.toDegrees(lat2) to Math.toDegrees(lng2)
    }

    init {
        // Reflect the rider's stored dash WiFi config (SSID may be blank until discovered).
        _ui.value = _ui.value.copy(
            ssid = dashConfig.ssid,
            wifiPassword = dashConfig.password,
        )
        publishWallpaper(wallpaperStore.currentInfo())

        // When we connect to a previously-unknown dash by prefix, Android can reveal the
        // exact SSID. Do not persist it until the rider confirms the pairing.
        wifiManager.onSsidResolved = { learned ->
            requestPairingConfirmation(learned)
        }

        // Independent, low-frequency battery tracking. Profile changes close the previous sample.
        viewModelScope.launch {
            combine(session.state, _ui) { state, ui ->
                if (state == DashState.STREAMING && ui.activeFps > 0)
                    com.example.opendash.dash.power.TrialProfile(ui.activeFps,ui.idleSeconds,ui.adaptiveMotion) else null
            }.distinctUntilChanged().collect { profile ->
                if (profile == null) batteryMonitor.finish() else batteryMonitor.begin(profile)
            }
        }

        // Refresh and calculate radar overlays independently of video pacing. Reuse the existing GPS.
        viewModelScope.launch { radarRepository.updates.collect { status -> _ui.update { it.copy(radarStatus=status) } } }
        viewModelScope.launch {
            combine(session.state,_ui.map { it.radarsEnabled to it.radarAuto }.distinctUntilChanged()) { state, flags -> state to flags }
                .distinctUntilChanged().collectLatest { (state, flags) ->
                    radarDisplay=RadarDisplay()
                    if(state!=DashState.STREAMING || !flags.first) return@collectLatest
                    while(isActive) {
                        val loc=location.location.value
                        if(loc!=null && RadarLogic.valid(loc.latitude,loc.longitude)) {
                            val center=GeoPoint(loc.latitude,loc.longitude)
                            val age=(android.os.SystemClock.elapsedRealtime()-loc.elapsedRealtimeNanos/1_000_000L).coerceAtLeast(0L)
                            if(age<=10_000L) radarRepository.request(center,radarAhead(center),flags.second)
                            val fresh=age<=3000L && loc.hasAccuracy() && loc.accuracy<=25f && loc.hasSpeed() && loc.speed>=1.5f
                            val bearing=if(fresh && loc.hasBearing()) loc.bearing.toDouble() else null
                            radarDisplay=withContext(Dispatchers.Default) { RadarLogic.nearby(radarRepository.points,center,bearing,fresh) }
                        } else radarDisplay=RadarDisplay()
                        delay(1000L)
                    }
                }
        }

        // Network callbacks arrive on main; invalidate the old UDP/auth/video session
        // immediately, even if StateFlow merges rapid Wi-Fi loss/return events.
        wifiManager.onLinkLost = {
            streamJob?.cancel()
            session.disconnect(sendStop = false)
            location.stop()
            _ui.update { it.copy(errorMessage = "Moto desligada ou link perdido. Reconexão automática.", lastDisconnectReason = "Android informou perda do Wi-Fi", disconnectCount = it.disconnectCount + 1, lastAckAgeMs = null, activeFps = 0, targetFps = 0, effectiveFps = 0f, decodedFps = 0f) }
        }

        viewModelScope.launch {
            combine(wifiManager.state, session.state) { wifi, dash -> wifi to dash }
                .collectLatest { (ws, dash) ->
                    refreshStage()
                    if (!userWantsConnection) return@collectLatest
                    if (ws.status != WifiConnStatus.CONNECTED || wifiManager.network == null) {
                        if (dash != DashState.IDLE) {
                            streamJob?.cancel()
                            session.disconnect(sendStop = false)
                        }
                        if (everStreamed) location.stop()
                        if (ws.status == WifiConnStatus.ERROR) _ui.update { it.copy(errorMessage = ws.error) }
                        return@collectLatest
                    }
                    if (dash == DashState.READY) {
                        location.start()
                        startStream()
                        return@collectLatest
                    }
                    if (dash == DashState.STREAMING) {
                        everStreamed = true
                        _ui.update { it.copy(errorMessage = null) }
                        return@collectLatest
                    }
                    if (dash != DashState.IDLE && dash != DashState.ERROR) return@collectLatest
                    streamJob?.cancel()
                    if (_ui.value.pendingPairingSsid != null || dashConfig.ssid.isBlank()) return@collectLatest
                    if (dash == DashState.ERROR) reconnectAttempt++
                    delay(com.example.opendash.dash.ReconnectPolicy.retryDelay(reconnectAttempt))
                    if (!userWantsConnection || wifiManager.state.value.status != WifiConnStatus.CONNECTED ||
                        _ui.value.pendingPairingSsid != null) return@collectLatest
                    val network = wifiManager.network ?: return@collectLatest
                    session.connect(dashConfig.ssid, network)
                }
        }

        session.onError = { msg ->
            _ui.update { it.copy(errorMessage = msg, lastDisconnectReason = msg, disconnectCount = it.disconnectCount + 1, lastAckAgeMs = null) }
        }
        // Native instrument data and mode selection remain under dash control.
        session.onButton = { btn ->
            interactionUntil = android.os.SystemClock.elapsedRealtime() + 2_000L
            val code = btn.toInt() and 0xFF
            val label = when (code) {
                BTN_MAP_ZOOM_IN -> { zoomIn(); "Aumentar zoom" }
                BTN_MAP_ZOOM_OUT -> { zoomOut(); "Diminuir zoom" }
                BTN_MAP_RECENTER -> { recenter(); "Recentralizar mapa" }
                BTN_NAV_STOP -> {
                    if (destLat != null && destLng != null) exitNavigation()
                    "Encerrar rota"
                }
                else -> "Comando nativo"
            }
            _ui.update { it.copy(lastButton = "$label (0x${code.toString(16).uppercase()})") }
        }
    }

    private fun refreshStage() {
        val wifi = wifiManager.state.value.status
        val dash = session.state.value
        val stage = when {
            dash == DashState.STREAMING -> ConnStage.STREAMING
            wifi == WifiConnStatus.ERROR -> ConnStage.ERROR
            userWantsConnection && wifi == WifiConnStatus.REQUESTING -> ConnStage.WIFI
            userWantsConnection && wifi == WifiConnStatus.CONNECTED && dash in listOf(DashState.IDLE, DashState.ERROR) -> ConnStage.WIFI
            dash == DashState.ERROR -> ConnStage.ERROR
            dash == DashState.AUTHENTICATING || dash == DashState.CONNECTING || dash == DashState.READY -> ConnStage.AUTH
            wifi == WifiConnStatus.REQUESTING || wifi == WifiConnStatus.CONNECTED -> ConnStage.WIFI
            else -> ConnStage.OFFLINE
        }
        _ui.value = _ui.value.copy(stage = stage)
    }

    // ── Connection ─────────────────────────────────────────────────────────

    fun connect() {
        if (_ui.value.stage == ConnStage.STREAMING || _ui.value.stage == ConnStage.AUTH || _ui.value.stage == ConnStage.WIFI) return
        userWantsConnection = true
        reconnectAttempt = 0; everStreamed = false
        session.respectNativeMode = false
        _ui.update { it.copy(nativeOnly = false, errorMessage = null, lastDisconnectReason = null, disconnectCount = 0, lastAckAgeMs = null) }
        DashKeepAliveService.start(getApplication())
        location.start()
        startRecording()

        // We must know the EXACT dash SSID before connecting — the dash validates it inside
        // the encrypted auth handshake (DashAuth), and Android redacts the SSID of a network
        // we've already joined. So if we don't have it stored, find it from a WiFi scan.
        if (dashConfig.needsDiscovery) {
            wifiManager.findDashSsid(dashConfig.ssidPrefix)?.let { found ->
                requestPairingConfirmation(found)
                return
            }
        }

        when {
            wifiManager.state.value.status == WifiConnStatus.CONNECTED -> {
                // FIX: guard against connecting with an unresolved prefix SSID
                val ssid = _ui.value.ssid
                if (ssid.isNotBlank() && ssid != dashConfig.ssidPrefix) {
                    session.connect(ssid, wifiManager.network)
                } else {
                    DebugLog.w("DashViewModel") { "connect() deferred — SSID not yet resolved ('$ssid')" }
                }
            }
            // Known SSID (stored or just found by scan) → exact connect + correct auth.
            dashConfig.ssid.isNotBlank() ->
                wifiManager.connect(dashConfig.ssid, dashConfig.password)
            // Couldn't find it in scan results — fall back to prefix discovery so we at
            // least associate (auth may still need the SSID; a rescan usually fixes it).
            else ->
                wifiManager.connect(dashConfig.ssidPrefix, dashConfig.password, prefixMatch = true)
        }
    }

    fun disconnect() {
        userWantsConnection = false
        reconnectAttempt = 0; everStreamed = false
        stopRecording()        // a connect→disconnect session = one saved ride
        teardown()
        session.disconnect()
        wifiManager.disconnect()
        location.stop()
        DashKeepAliveService.stop(getApplication())
        refreshStage()
    }

    // ── Ride recording (the connected session) ───────────────────────────────
    private fun startRecording() {
        if (recorder.isRecording) return
        recorder.start()
        sessionDistanceM = 0.0
        sessionStartedAt = android.os.SystemClock.elapsedRealtime()
        recordJob = viewModelScope.launch {
            location.location.collect { loc ->
                if (loc != null) {
                    recorder.add(loc.latitude, loc.longitude, loc.speed, loc.accuracy, loc.time)
                    sessionDistanceM = recorder.currentDistanceMeters
                    val lat = destLat; val lng = destLng
                    if (lat != null && lng != null && route == null && initialRouteJob?.isActive != true &&
                        (lastInitialRouteAttempt == 0L || android.os.SystemClock.elapsedRealtime() - lastInitialRouteAttempt > 7_000L)) {
                        fetchRoute(lat, lng)
                    }
                }
            }
        }
    }

    private fun stopRecording() {
        recordJob?.cancel(); recordJob = null
        if (!recorder.isRecording) return
        val ride = recorder.stop() ?: return   // null = trivial session, don't save
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { repo.addRide(ride) }
    }

    // ── Dash WiFi config (Settings) ──────────────────────────────────────────
    fun setSsid(s: String) { dashConfig.ssid = s.trim(); _ui.value = _ui.value.copy(ssid = s.trim()) }
    fun setWifiPassword(p: String) { dashConfig.password = p; _ui.value = _ui.value.copy(wifiPassword = p) }
    /** Forget the paired dash so the next connect rediscovers any RE_* dash by prefix. */
    fun forgetDash() {
        dashConfig.forgetDash()
        _ui.value = _ui.value.copy(ssid = "", pendingPairingSsid = null)
    }

    fun confirmDiscoveredDash() {
        val ssid = _ui.value.pendingPairingSsid?.trim().orEmpty()
        if (ssid.isBlank()) return
        dashConfig.ssid = ssid
        _ui.value = _ui.value.copy(ssid = ssid, pendingPairingSsid = null, errorMessage = null)
        if (!userWantsConnection) return
        when (wifiManager.state.value.status) {
            WifiConnStatus.CONNECTED -> session.connect(ssid, wifiManager.network)
            else -> wifiManager.connect(ssid, dashConfig.password)
        }
    }

    fun rejectDiscoveredDash() {
        _ui.value = _ui.value.copy(
            pendingPairingSsid = null,
            ssid = dashConfig.ssid,
            errorMessage = "Dash pairing cancelled",
        )
        if (dashConfig.needsDiscovery) {
            disconnect()
        }
    }

    private fun requestPairingConfirmation(learnedSsid: String) {
        val ssid = learnedSsid.trim()
        if (ssid.isBlank()) return
        if (dashConfig.ssid == ssid) {
            _ui.value = _ui.value.copy(ssid = ssid, pendingPairingSsid = null)
            return
        }
        _ui.value = _ui.value.copy(
            ssid = ssid,
            pendingPairingSsid = ssid,
            errorMessage = null,
        )
    }

    fun setWallpaperFromUri(
        uri: Uri,
        horizontalBias: Float = 0f,
        verticalBias: Float = 0f,
        fit: DashWallpaperFit = DashWallpaperFit.CROP,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(wallpaperSaving = true, wallpaperError = null) }
            runCatching {
                wallpaperStore.saveFromUri(uri, horizontalBias, verticalBias, fit)
                wallpaperStore.currentInfo()
            }.onSuccess { info ->
                    invalidateWallpaperFrame()
                    publishWallpaper(info, saving = false, error = null)
                }
                .onFailure { err ->
                    val msg = err.message ?: "Unable to save wallpaper"
                    _ui.update {
                        it.copy(
                            wallpaperSaving = false,
                            wallpaperError = msg,
                            errorMessage = msg,
                        )
                    }
                }
        }
    }

    fun addWallpapersFromUris(uris: List<Uri>) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(wallpaperSaving = true, wallpaperError = null) }
            runCatching {
                wallpaperStore.saveManyFromUris(uris)
                wallpaperStore.currentInfo()
            }.onSuccess { info ->
                invalidateWallpaperFrame()
                publishWallpaper(info, saving = false, error = null)
            }.onFailure { err ->
                val msg = err.message ?: "Unable to save wallpapers"
                _ui.update {
                    it.copy(
                        wallpaperSaving = false,
                        wallpaperError = msg,
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun updateCurrentWallpaperOptions(
        horizontalBias: Float,
        verticalBias: Float,
        fit: DashWallpaperFit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(wallpaperSaving = true, wallpaperError = null) }
            runCatching {
                wallpaperStore.updateCurrentOptions(horizontalBias, verticalBias, fit)
                    ?: error("No wallpaper selected")
            }.onSuccess { info ->
                invalidateWallpaperFrame()
                publishWallpaper(info, saving = false, error = null)
            }.onFailure { err ->
                val msg = err.message ?: "Unable to update wallpaper"
                _ui.update {
                    it.copy(
                        wallpaperSaving = false,
                        wallpaperError = msg,
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    fun clearWallpaper() {
        viewModelScope.launch(Dispatchers.IO) {
            val next = wallpaperStore.clearCurrent()
            invalidateWallpaperFrame()
            publishWallpaper(next, saving = false, error = null)
        }
    }

    fun cycleWallpaperFromSettings(delta: Int) {
        cycleWallpaper(delta)
    }

    private fun cycleWallpaper(delta: Int) {
        val next = wallpaperStore.cycle(delta)
        invalidateWallpaperFrame()
        publishWallpaper(next)
    }

    private fun invalidateWallpaperFrame() {
        wallpaperFrameRevision++
        camMoving = true
    }

    private fun publishWallpaper(
        info: DashWallpaperInfo?,
        saving: Boolean = _ui.value.wallpaperSaving,
        error: String? = _ui.value.wallpaperError,
    ) {
        val gallery = wallpaperStore.allInfos()
        val index = info?.let { current -> gallery.indexOfFirst { it.slot == current.slot } } ?: -1
        _ui.update {
            it.copy(
                wallpaperPath = info?.path,
                wallpaperKind = info?.kind,
                wallpaperFit = info?.fit ?: DashWallpaperFit.CROP,
                wallpaperCropX = info?.horizontalBias ?: 0f,
                wallpaperCropY = info?.verticalBias ?: 0f,
                wallpaperGalleryCount = gallery.size,
                wallpaperGalleryIndex = if (index >= 0) index else 0,
                wallpaperSaving = saving,
                wallpaperError = error,
                errorMessage = error ?: it.errorMessage,
            )
        }
    }

    private fun isIdleWallpaperMode(): Boolean =
        false // Map-only edition: never substitute wallpaper for the live map.

    private fun isNextWallpaperButton(code: Int): Boolean =
        code == 0x06 || code == 0x09 || code == 0x22

    private fun isPreviousWallpaperButton(code: Int): Boolean =
        code == 0x05 || code == 0x07 || code == 0x0A

    // ── Destination + routing ───────────────────────────────────────────────

    fun prefetchTiles(lat: Double, lng: Double) {
        val loc = location.location.value
        tiles.prefetch(lat, lng, loc?.latitude, loc?.longitude)
    }

    fun setDestination(name: String, lat: Double?, lng: Double?, selectedRoute: Route? = null) = synchronized(navigationLock) {
        setVideoTestMode(0)
        navigationGeneration++
        initialRouteJob?.cancel(); arrivalCount = 0; arrivalFix = Long.MIN_VALUE
        rerouteJob?.cancel(); rerouting = false; offRouteSince = 0L; lastRerouteAt = 0L
        lastInitialRouteAttempt = 0L
        _ui.update { it.copy(recalculating = false) }
        _ui.value = _ui.value.copy(
            destinationName = name, hasRoute = selectedRoute != null, navigationNotice = null,
            destLatLng = if (lat != null && lng != null) lat to lng else null,
            routePoints = selectedRoute?.geometry.orEmpty(),
        )
        destLat = lat
        destLng = lng
        route = selectedRoute
        progressM = 0.0
        smoothEtaSec = 0.0; etaArrivalMs = 0L   // fresh ETA for the new route
        voice.resetTrip()   // fresh announcements for the new route
        session.updateRouteCard(name)
        if (lat != null && lng != null) {
            val loc = location.lastKnown()
            tiles.prefetch(lat, lng, loc?.latitude, loc?.longitude)
            if (selectedRoute == null) fetchRoute(lat, lng)
        }
    }

    /** Drop the destination/route → free roam. The map keeps streaming and follows the rider. */
    fun exitNavigation() { finishNavigation(false) }

    private fun finishNavigation(arrived: Boolean) = synchronized(navigationLock) {
        navigationGeneration++
        arrivalCount = 0; arrivalFix = Long.MIN_VALUE
        initialRouteJob?.cancel()
        rerouteJob?.cancel(); rerouting = false
        _ui.update { it.copy(recalculating = false) }
        destLat = null
        destLng = null
        route = null
        progressM = 0.0
        offRouteSince = 0L
        panX = 0f; panY = 0f; followMode = true
        smoothEtaSec = 0.0; etaArrivalMs = 0L
        voice.resetTrip()
        _ui.value = _ui.value.copy(
            destinationName = null,
            hasRoute = false,
            destLatLng = null,
            routePoints = emptyList(),
            remainingKm = null,
            etaMinutes = null,
            maneuver = null,
            offRoute = false,
            followMode = true,
            navigationNotice = if (arrived) "Você chegou ao destino" else "Navegação finalizada",
        )
        session.updateRouteCard("OpenDash")   // dash card → name + 0.0 km, nav off
    }

    /** Compute the road route now (while internet is reachable) and cache it. */
    private var initialRouteJob: Job? = null
    private var lastInitialRouteAttempt = 0L
    private fun fetchRoute(destLatV: Double, destLngV: Double) {
        initialRouteJob?.cancel()
        val loc = location.lastKnown()
        if (loc == null) {
            DebugLog.w("DashViewModel") { "fetchRoute: no origin location yet" }
            return
        }
        lastInitialRouteAttempt = android.os.SystemClock.elapsedRealtime()
        val generation = navigationGeneration
        initialRouteJob = viewModelScope.launch {
            val r = Router.route(GeoPoint(loc.latitude, loc.longitude), GeoPoint(destLatV, destLngV))
            if (!isActive || navigationGeneration != generation || destLat != destLatV || destLng != destLngV) return@launch
            if (r != null) {
                route = r
                tiles.prefetchRoute(r.geometry)
                _ui.value = _ui.value.copy(hasRoute = true, routePoints = r.geometry)
                DebugLog.i("DashViewModel") { "Route ready: ${r.geometry.size} pts, ${r.totalMeters.toInt()} m" }
            } else {
                DebugLog.w("DashViewModel") { "Router returned null" }
            }
        }
    }

    // ── Map controls ────────────────────────────────────────────────────────

    fun zoomIn() = changeZoom(1)
    fun zoomOut() = changeZoom(-1)
    private fun changeZoom(delta: Int) = synchronized(navigationLock) {
        applyZoomLocked(zoom+delta)
    }

    fun setInitialZoom(value: Int) = synchronized(navigationLock) {
        val next=value.coerceIn(11,20)
        fpsPreferences.edit().putInt("initial_map_zoom",next).apply()
        _ui.update { it.copy(initialZoom=next) }
        applyZoomLocked(next)
    }

    private fun applyZoomLocked(value: Int) {
        val previous=zoom
        val next=value.coerceIn(11,20)
        if (next==previous) return
        val factor=Math.pow(2.0,(next-previous).toDouble()).toFloat()
        panX *= factor; panY *= factor
        zoom=next
        interactionUntil=android.os.SystemClock.elapsedRealtime()+2_000L
        _ui.update { it.copy(mapZoom=next) }
    }
    fun panBy(dx: Float, dy: Float) = manualPan(dx, dy)
    fun recenter() {
        panX = 0f; panY = 0f; followMode = true
        _ui.value = _ui.value.copy(followMode = true)
    }
    fun toggleHeadingUp() {
        headingUp = !headingUp
        _ui.value = _ui.value.copy(headingUp = headingUp)
    }

    private fun manualPan(dx: Float, dy: Float) {
        panX += dx; panY += dy
        followMode = false
        lastManualPanAt = System.currentTimeMillis()
        _ui.value = _ui.value.copy(followMode = false)
    }

    // ── Video + nav loop ────────────────────────────────────────────────────

    fun setMapTheme(theme: MapTheme) {
        fpsPreferences.edit().putString("map_theme",theme.name).apply()
        _ui.update { it.copy(mapTheme=theme,mapDark=theme.isDark(systemDark())) }
        interactionUntil = android.os.SystemClock.elapsedRealtime()+2_000L
    }

    private fun radarAhead(center:GeoPoint):GeoPoint? {
        val r=route ?: return null
        if(r.geometry.isEmpty() || r.cumulative.size!=r.geometry.size) return null
        val target=(progressM+40_000.0).coerceAtMost(r.totalMeters)
        val index=r.cumulative.binarySearch(target).let { if(it>=0) it else -it-1 }.coerceIn(0,r.geometry.lastIndex)
        return r.geometry[index].takeIf { GeoPoint.distMeters(center,it)>=25_000.0 }
    }

    fun setRadarsEnabled(enabled:Boolean) {
        fpsPreferences.edit().putBoolean("radars_enabled",enabled).apply()
        _ui.update { it.copy(radarsEnabled=enabled) }
        if(!enabled) radarDisplay=RadarDisplay()
    }
    fun setRadarAlertStyle(style:RadarAlertStyle) {
        val next=style.clamped()
        fpsPreferences.edit().putInt("radar_alert_size",next.sizePercent).putInt("radar_alert_x",next.horizontal).putInt("radar_alert_y",next.vertical).apply()
        _ui.update { it.copy(radarAlertStyle=next) }
    }
    fun setVideoTestMode(mode:Int) {
        _ui.update { it.copy(videoTestMode=if(destLat==null && destLng==null) mode.coerceIn(0,4) else 0) }
    }
    private fun currentVideoTestMode():Int = if(destLat==null && destLng==null) _ui.value.videoTestMode else 0

    fun setRadarAuto(enabled:Boolean) {
        fpsPreferences.edit().putBoolean("radar_auto",enabled).apply()
        _ui.update { it.copy(radarAuto=enabled) }
    }
    fun refreshRadars() {
        val loc=location.lastKnown()?.takeIf { RadarLogic.valid(it.latitude,it.longitude) }
        if(loc==null) { _ui.update { it.copy(radarStatus=it.radarStatus.copy(notice="Sem localização; abra o mapa ou conecte a moto")) }; return }
        val center=GeoPoint(loc.latitude,loc.longitude)
        radarRepository.request(center,radarAhead(center),true,force=true)
    }

    fun setReducedMap(enabled: Boolean) {
        fpsPreferences.edit().putBoolean("reduced_map", enabled).apply()
        _ui.update { it.copy(reducedMap = enabled) }
    }

    fun setIdleSeconds(seconds: Int) {
        val value=seconds.coerceIn(0,120)
        fpsPreferences.edit().putInt("idle_seconds",value).apply()
        _ui.update { it.copy(idleSeconds=value) }
    }

    fun resetBatteryTrial() = batteryMonitor.resetCurrent()
    fun clearBatteryHistory() = batteryMonitor.clearHistory()

    fun setAdaptiveMotion(enabled: Boolean) {
        fpsPreferences.edit().putBoolean("adaptive_motion", enabled).apply()
        _ui.update { it.copy(adaptiveMotion = enabled) }
    }

    fun setMaxFps(fps: Int) {
        selectedMode = FrameRateMode.fromFps(fps)
        fpsPreferences.edit().putInt("stable_max_fps", selectedMode.maxFps).apply()
        _ui.update { it.copy(requestedFps = selectedMode.maxFps) }
    }

    private fun startStream() {
        val previous = streamJob
        previous?.cancel()
        streamJob = viewModelScope.launch(Dispatchers.Default) {
            previous?.join()
            ensureActive()
            if (session.state.value != DashState.READY) return@launch
            val generation = session.connectionGeneration
            var sendFailed=false
            val packetizer = RtpPacketizer { rtpPkt ->
                if(session.connectionGeneration!=generation || !session.sendRtp(rtpPkt)) sendFailed=true
            }
            var nalProc = NalProcessor()
            val queue = PacedVideoQueue(3)
            val clock = VideoRtpClock()
            val targetRate = java.util.concurrent.atomic.AtomicInteger(selectedMode.maxFps)
            val needSync = java.util.concurrent.atomic.AtomicBoolean(false)
            val sentCount = java.util.concurrent.atomic.AtomicInteger(0)
            val renderedTiming=FrameIntervalWindow()
            val encodedTiming=FrameIntervalWindow()
            val sentTiming=FrameIntervalWindow()
            val worstSend=java.util.concurrent.atomic.AtomicLong(0L)
            val worstQueue=java.util.concurrent.atomic.AtomicLong(0L)
            val lastIdrBytes=java.util.concurrent.atomic.AtomicInteger(0)
            encodedFrames.set(0)
            val onEncoded: (ByteArray, Long) -> Unit = { bytes, ptsUs ->
                val now=android.os.SystemClock.elapsedRealtime()
                nalProc.process(bytes,ptsUs,now)?.let { frame ->
                    encodedTiming.record(now)
                    session.trial?.encode(now)
                    encodedFrames.incrementAndGet()
                    if(frame.key) lastIdrBytes.set(frame.bytes)
                    if(queue.offer(frame)) needSync.set(true)
                }
            }
            var activeMode = selectedMode
            fun prepare(mode: FrameRateMode):DashEncoder {
                queue.reset(); nalProc=NalProcessor()
                return DashEncoder(onEncoded,mode).also { it.prepare() }
            }
            var enc: DashEncoder? = null
            var sender: Job? = null
            var baseline=0L to 0L
            fun finishTrial(now:Long,reason:String) {
                val trial=session.trial ?: return
                session.trial=null
                val counts=queue.counters()
                val report=trial.report(now,reason,counts.first-baseline.first,counts.second-baseline.second)
                _ui.update { it.copy(trialReports=(listOf(report)+it.trialReports).take(6),trialSeconds=0,trialNotice=reason) }
            }
            try {
                enc = try { prepare(activeMode) } catch (e: Exception) {
                    activeMode = FrameRateMode.COMPATIBILITY
                    prepare(activeMode)
                }
                ensureActive()
                if (session.state.value != DashState.READY || session.connectionGeneration != generation) return@launch
                var pacer = com.example.opendash.dash.video.StableFramePacer(activeMode)
                camInit = false; lastTickNs = 0L; lastFixTime = 0L
                motion.reset(); lastTravelHeading = 0f; lastPhoneUpdate = 0L
                synchronized(navigationLock) { cachedNav = null; lastNavFix = Long.MIN_VALUE; arrivalCount = 0; arrivalFix = Long.MIN_VALUE }
                targetRate.set(activeMode.maxFps)
                session.ackIntervals.reset()
                _ui.update { it.copy(activeFps = activeMode.maxFps, targetFps = activeMode.maxFps,
                    frameCount = 0, effectiveFps = 0f, decodedFps = 0f, worstFrameMs = 0L, videoDiagnostics=VideoDiagnostics(),
                    fpsNotice = if (activeMode != selectedMode) "Codificador: perfil de compatibilidade." else null) }
                session.startStreaming()
                // Independent paced worker: a batch of codec outputs is never sent as a burst.
                sender=launch(Dispatchers.IO) {
                    var lastStart=-1L
                    while(isActive && session.connectionGeneration==generation) {
                        val entry=queue.take()
                        val wait=VideoSendCadence.delayMs(lastStart,android.os.SystemClock.elapsedRealtime(),targetRate.get())
                        if(wait>0L) delay(wait)
                        if(!queue.isCurrent(entry)) continue
                        val start=android.os.SystemClock.elapsedRealtime()
                        val frame=entry.unit
                        val ts=clock.next(frame.ptsUs,targetRate.get())
                        // All NALs of this frame share one timestamp; only the last has the marker.
                        // Retain firmware-specific SPS/PPS/IDR bundling and existing RTP socket.
                        sendFailed=false
                        for(i in frame.nals.indices) packetizer.packetize(frame.nals[i],i==frame.nals.lastIndex,ts)
                        lastStart=start
                        sentTiming.record(start)
                        sentCount.incrementAndGet()
                        val duration=android.os.SystemClock.elapsedRealtime()-start
                        session.trial?.send(start,start-frame.queuedMs,duration,frame.bytes,frame.key,sendFailed)
                        worstSend.updateAndGet { maxOf(it,duration) }
                        worstQueue.updateAndGet { maxOf(it,start-frame.queuedMs) }
                    }
                }
                var fpsAt = android.os.SystemClock.elapsedRealtime()
                var fpsCount = 0
                var sentAt = 0
                var decodedAt = session.decodedFrames
                var lowAckWindows = 0
                var workTotal = 0L; var workCount = 0; var worstWork = 0L; var worstRender=0L
                var lastProjectionRevision = session.projectionRevision
                var lastRecovery = 0L
                var failures = 0
                var lastReduced = _ui.value.reducedMap
                var lastTestMode=0
                var lastQueueSync=Long.MIN_VALUE
                while (isActive && session.state.value == DashState.STREAMING && session.connectionGeneration == generation) {
                    val start = android.os.SystemClock.elapsedRealtime()
                    try {
                        val video = enc ?: error("Codificador indisponível")
                        val reduced = _ui.value.reducedMap
                        var testMode=currentVideoTestMode()
                        val currentFix=location.location.value
                        val moving=currentFix!=null && currentFix.hasSpeed() && currentFix.speed>1.4f &&
                            (start-currentFix.elapsedRealtimeNanos/1000000L) in 0L..3000L
                        val done=session.trial?.let { start-it.start>=30000L } == true
                        if(testMode!=0 && (moving || done)) {
                            testMode=0
                            _ui.update { it.copy(videoTestMode=0) }
                        }
                        if(testMode!=lastTestMode) {
                            finishTrial(start,when { moving->"Movimento detectado"; done->"Concluído"; else->"Interrompido" })
                            if(testMode!=0) {
                                baseline=queue.counters()
                                session.trial=com.example.opendash.dash.video.TrialLog(testMode,start,activeMode.maxFps,zoom,_ui.value.adaptiveMotion)
                                _ui.update { it.copy(trialNotice="Em andamento",trialSeconds=0) }
                            }
                        }
                        val trial=session.trial
                        val elapsedTrial=if(trial==null) 0L else start-trial.start
                        if(trial!=null && _ui.value.trialSeconds!=(elapsedTrial/1000).toInt())
                            _ui.update { it.copy(trialSeconds=(elapsedTrial/1000).toInt()) }
                        if(lastProjectionRevision != session.projectionRevision || reduced != lastReduced || testMode!=lastTestMode) {
                            lastProjectionRevision=session.projectionRevision; lastReduced=reduced; lastTestMode=testMode
                            queue.reset()
                            needSync.set(true)
                            lowAckWindows=0
                        }
                        if(needSync.get() && (lastQueueSync==Long.MIN_VALUE || start-lastQueueSync>=500L)) {
                            needSync.set(false); lastQueueSync=start
                            runCatching { video.requestSyncFrame() }
                        }
                        video.drain()
                        tick(render = true)
                        val frame = if(trial!=null && testMode>=3) {
                            val p=trial.pose(elapsedTrial)
                            MapRenderer.Frame(centerLat=p.lat,centerLng=p.lng,zoom=zoom,headingUp=true,heading=p.heading,
                                riderLat=p.lat,riderLng=p.lng,darkTheme=_ui.value.mapDark)
                        } else preparedFrame
                        val renderStart=android.os.SystemClock.elapsedRealtime()
                        video.renderFrame { canvas -> drawProjection(canvas, frame, reduced) }
                        val renderEnd=android.os.SystemClock.elapsedRealtime()
                        renderedTiming.record(renderEnd)
                        trial?.render(renderEnd,renderEnd-renderStart,testMode!=2 && mapRenderer.missingTile,
                            FrameRatePolicy.target(activeMode,true,_ui.value.thermal))
                        worstRender=maxOf(worstRender,renderEnd-renderStart)
                        video.drain()
                        failures = 0
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures++
                        DebugLog.e("DashViewModel", { "Falha de quadro #$failures" }, e)
                        if (failures >= 3) {
                            enc?.release(); enc = null
                            activeMode = FrameRateMode.COMPATIBILITY
                            pacer = com.example.opendash.dash.video.StableFramePacer(activeMode)
                            targetRate.set(activeMode.maxFps)
                            enc = prepare(activeMode)
                            _ui.update { it.copy(activeFps = 4, fpsNotice = "Vídeo recuperado em 4 FPS.") }
                            failures = 0
                        }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val work = (now-start).coerceAtLeast(0L)
                    workTotal += work; workCount++; worstWork = maxOf(worstWork, work)
                    if (now - fpsAt >= 2000L) {
                        val count = encodedFrames.get()
                        val sent=sentCount.get()
                        val elapsed = now-fpsAt
                        val fps = (count-fpsCount)*1000f/elapsed
                        val sentFps=(sent-sentAt)*1000f/elapsed
                        val decoded = session.decodedFrames
                        val confirmed = (decoded-decodedAt)*1000f/elapsed
                        if (confirmed > 0f && reconnectAttempt != 0) reconnectAttempt = 0
                        val target = _ui.value.targetFps
                        lowAckWindows = if (target > 5 && sentFps >= 4 && confirmed > 0f && confirmed < sentFps * 0.25f && currentVideoTestMode()==0) lowAckWindows+1 else 0
                        if (lowAckWindows >= 3 && now-lastRecovery > 15000L) {
                            val lower = FrameRatePolicy.lower(activeMode)
                            if (lower != activeMode) {
                                enc?.release(); enc = null
                                activeMode = lower
                                targetRate.set(activeMode.maxFps)
                                enc = prepare(activeMode)
                                pacer = com.example.opendash.dash.video.StableFramePacer(activeMode)
                                _ui.update { it.copy(activeFps = activeMode.maxFps, fpsNotice = "Perfil ajustado após baixa confirmação sustentada.") }
                            }
                            lastRecovery = now
                            lowAckWindows = 0
                        }
                        if (fps < 0.5f && now-lastRecovery > 15000L) {
                            runCatching { enc?.requestSyncFrame() }
                            lastRecovery = now
                        }
                        val modeLabel = when (session.nativeDisplayMode) {
                            com.example.opendash.dash.protocol.NativeDisplayMode.ANALOG -> "Analógico"
                            com.example.opendash.dash.protocol.NativeDisplayMode.DIGITAL -> "Digital"
                            else -> "Desconhecido"
                        }
                        val counters=queue.counters()
                        val metrics=VideoDiagnostics(renderedTiming.snapshot(),encodedTiming.snapshot(),sentTiming.snapshot(),
                            session.ackIntervals.snapshot(),sentFps,worstRender,worstSend.getAndSet(0L),worstQueue.getAndSet(0L),
                            lastIdrBytes.get(),counters.first,counters.second)
                        _ui.update { it.copy(effectiveFps = fps, decodedFps = confirmed, frameCount = count,videoDiagnostics=metrics,
                            frameWorkMs = workTotal.toFloat()/workCount.coerceAtLeast(1), worstFrameMs = worstWork,
                            nativeDisplayMode = modeLabel, projectionPaused = false, lastAckAgeMs = com.example.opendash.dash.ReconnectPolicy.confirmationAge(now,session.lastFrameConfirmationMs)) }
                        fpsAt = now; fpsCount = count; sentAt=sent; decodedAt = decoded
                        workTotal = 0; workCount = 0; worstWork = 0L; worstRender=0L
                    }
                    val target = pacer.target(now, camMoving || now < interactionUntil || currentVideoTestMode()!=0, _ui.value.thermal, _ui.value.idleSeconds)
                    targetRate.set(target)
                    if (_ui.value.targetFps != target) _ui.update { it.copy(targetFps = target) }
                    delay(com.example.opendash.dash.video.StableFramePacer.nextDelay(start, now, target))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.e("DashViewModel", { "Falha de vídeo" }, e)
                if (session.connectionGeneration == generation) {
                    _ui.update { it.copy(errorMessage = "Falha no codificador. Reconectando.", lastDisconnectReason = "Falha no codificador: ${e.javaClass.simpleName}", disconnectCount = it.disconnectCount + 1) }
                    session.disconnect(sendStop = false)
                }
            } finally {
                sender?.cancel()
                finishTrial(android.os.SystemClock.elapsedRealtime(),"Conexão encerrada")
                _ui.update { it.copy(videoTestMode=0) }
                enc?.release()
            }
        }
    }

    /** Compute nav state, push nav-info to the dash, and redraw the frame only if it changed. */
    private fun tick(render: Boolean = true) = synchronized(navigationLock) {
        // Revert to follow mode after the rider stops nudging the joystick.
        if (!followMode && System.currentTimeMillis() - lastManualPanAt > MANUAL_IDLE_MS) {
            panX = 0f; panY = 0f; followMode = true
            _ui.value = _ui.value.copy(followMode = true)
        }

        val loc = location.location.value
        val r = route
        val dLat = destLat; val dLng = destLng

        // Default to raw GPS; map-matching below snaps it onto the route when on it.
        matchedLat = loc?.latitude
        matchedLng = loc?.longitude

        var remainingM: Double? = null
        var etaSec: Double? = null
        // Keep the last heading on GPS dropout (tunnels) — don't snap the map to north.
        if (loc != null && loc.hasBearing() && loc.hasSpeed() && loc.speed >= 1.5f && loc.accuracy <= 35f) lastTravelHeading = loc.bearing
        val heading = lastTravelHeading
        var offRoute = false

        if (r != null && loc != null && dLat != null && dLng != null) {
            val fix = loc.elapsedRealtimeNanos
            val newMatch = fix != lastNavFix || r !== lastNavRoute || navigationGeneration != lastNavGeneration || cachedNav == null
            val ns = if (newMatch) trackProgress(r, GeoPoint(loc.latitude, loc.longitude)).also {
                cachedNav = it; lastNavFix = fix; lastNavRoute = r; lastNavGeneration = navigationGeneration
            } else cachedNav!!
            remainingM = ns.remainingM
            val headingKnown = loc.hasBearing() && loc.speed >= 1.5f
            val headingOff = headingKnown && angleDelta(loc.bearing, ns.heading) > 50f
            val fresh = loc.accuracy <= 25f && (android.os.SystemClock.elapsedRealtime() - loc.elapsedRealtimeNanos / 1_000_000L) in 0L..3000L
            offRoute = fresh && (ns.snapDist > maxOf(45.0, loc.accuracy * 2.5) ||
                (headingOff && ns.snapDist > maxOf(22.0, loc.accuracy * 1.5)))
            // NOTE: no marker snapping. Raw GPS is accurate; snapping to the route
            // polyline pinned the rider onto a parallel road in dense areas (showed
            // "Indira Enclave" when actually at "Isha"). trackProgress is still used
            // for nav distances + off-route/reroute detection (ns.offRoute), just not
            // to move the displayed marker.
            // Keep last reliable travel heading at low speed.
            val speed = if (loc.speed > 0.5f) loc.speed.toDouble() else 11.0
            // Smooth the ETA so it doesn't flicker every second with raw speed; recompute the
            // absolute arrival clock only every 5 s so "arrives 1:32 PM" stays steady.
            val rawEta = ns.remainingM / speed
            if (newMatch) smoothEtaSec = if (smoothEtaSec <= 0.0) rawEta else smoothEtaSec + (rawEta - smoothEtaSec) * 0.25
            etaSec = smoothEtaSec
            val nowMs = System.currentTimeMillis()
            if (etaArrivalMs == 0L || nowMs - lastArrivalCalcMs > 5_000) {
                etaArrivalMs = nowMs + (smoothEtaSec * 1000).toLong()
                lastArrivalCalcMs = nowMs
            }
            // Feed the dash's own turn-by-turn widget with CORRECT distances (next-turn
            // + total remaining) and real arrival time. Glyph stays CONTINUE until
            // other codes are verified.
            if (newMatch) {
            val (pv, pu) = toDashDistance(ns.nextTurnM)
            val (tv, tu) = toDashDistance(ns.remainingM)
            val arrival = java.util.Calendar.getInstance().apply {
                add(java.util.Calendar.SECOND, etaSec!!.toInt())
            }
            val etaHHMM = "%02d%02d".format(
                arrival.get(java.util.Calendar.HOUR_OF_DAY), arrival.get(java.util.Calendar.MINUTE)
            )
            session.updateNavInfo(DashCommands.NAV_MANEUVER_CONTINUE, pv, pu, tv, tu, etaHHMM)
            // Spoken/chime turn guidance (no-op when voice mode is OFF).
            voice.maybeAnnounce(ns.nextManeuver, ns.nextTurnM, ns.remainingM)
            }
            // Two distinct fresh fixes near the requested or snapped destination.
            if (fix != arrivalFix) {
                arrivalFix = fix
                val destDistance = GeoPoint.distMeters(GeoPoint(loc.latitude, loc.longitude), GeoPoint(dLat, dLng))
                val nearEnd = r.destination?.let { GeoPoint.distMeters(GeoPoint(loc.latitude, loc.longitude), it) } ?: Double.MAX_VALUE
                val freshFix = loc.accuracy <= 25f && (android.os.SystemClock.elapsedRealtime() - fix / 1_000_000L) in 0L..3000L
                arrivalCount = if (freshFix && ns.remainingM <= 40.0 && minOf(destDistance, nearEnd) <= 30.0) arrivalCount + 1 else 0
                if (arrivalCount >= 2) { finishNavigation(true); preparedFrame = null; return@synchronized }
            }
        } else if (loc != null && dLat != null && dLng != null) {
            remainingM = GeoPoint.distMeters(
                GeoPoint(loc.latitude, loc.longitude), GeoPoint(dLat, dLng)
            )
        }

        // Recompute the route if the rider has clearly left it for a few seconds.
        maybeReroute(offRoute, loc)

        val fixAgeMs = loc?.let { (android.os.SystemClock.elapsedRealtime() - it.elapsedRealtimeNanos / 1_000_000L).coerceAtLeast(0L) } ?: Long.MAX_VALUE
        gpsStatus = when {
            loc == null || fixAgeMs > 4_000L -> GpsStatus.LOST
            loc.accuracy > 25f -> GpsStatus.WEAK
            else -> GpsStatus.GOOD
        }

        // Limit phone recomposition while keeping the off-screen video independent.
        val phoneNow = android.os.SystemClock.elapsedRealtime()
        if (phoneNow-lastPhoneUpdate >= 500L) {
        lastPhoneUpdate = phoneNow
        _ui.update { it.copy(
            hasGps = loc != null,
            gpsStatus = gpsStatus,
            gpsAgeMs = fixAgeMs.takeIf { it != Long.MAX_VALUE }?.let { it / 100 * 100 },
            riderLat = matchedLat,
            riderLng = matchedLng,
            riderBearing = heading,
            remainingKm = remainingM?.let { it / 1000.0 },
            etaMinutes = etaSec?.let { (it / 60.0).toInt() },
            maneuver = null,
            offRoute = offRoute,
        ) }
        }

        val monoNow = android.os.SystemClock.elapsedRealtime()
        if (monoNow - lastThermalCheck >= 2_000L) {
            updateThermal(); lastThermalCheck = monoNow
            if (_ui.value.mapTheme == MapTheme.AUTO) {
                val dark = systemDark()
                _ui.update { if(it.mapTheme == MapTheme.AUTO && it.mapDark != dark) it.copy(mapDark=dark) else it }
            }
        }

        // ── Predictive, framerate-independent camera (CarPlay-smooth) ──
        // Interpolate only the visible map; routing above always uses raw fixes.
        motion.adaptiveMotion = _ui.value.adaptiveMotion
        if (loc != null && loc.elapsedRealtimeNanos != lastFixTime) {
            lastFixTime = loc.elapsedRealtimeNanos
            motion.accept(loc.latitude, loc.longitude,
                if (loc.hasSpeed()) loc.speed.toDouble() else 0.0,
                if (loc.hasBearing() && loc.speed >= 1.5f) loc.bearing.toDouble() else null,
                loc.accuracy.toDouble(), monoNow,
                (monoNow - loc.elapsedRealtimeNanos / 1_000_000L).coerceAtLeast(0L))
        }
        val rider = if (loc == null) null else motion.position(monoNow)?.let { it.lat to it.lng }

        val haveTarget = rider != null || (dLat != null && dLng != null)
        val targetLat = rider?.first ?: dLat ?: camLat
        val targetLng = rider?.second ?: dLng ?: camLng

        // Time-based smoothing: alpha derived from the real frame interval + a time
        // constant, so motion is equally smooth at any (dynamic) frame rate.
        val nowNs = System.nanoTime()
        val dt = if (lastTickNs == 0L) 0.042 else ((nowNs - lastTickNs) / 1e9).coerceIn(0.0, 0.5)
        lastTickNs = nowNs
        // Small heading changes are filtered more; sharp curves respond faster. Same frame rate.
        val headingChange = kotlin.math.abs((((heading-camHdg)%360f)+540f)%360f-180f)
        val headingTau=if(headingChange>25f) 0.08 else if(headingChange>8f) 0.12 else 0.20
        val a = if (camInit) (1.0 - Math.exp(-dt / headingTau)) else 1.0

        val prevLat = camLat; val prevLng = camLng
        if (haveTarget) {
            if (!camInit) { camLat = targetLat; camLng = targetLng; camHdg = heading; camInit = true }
            else {
                // Position is already smoothed by MotionInterpolator. Avoid a second lag filter.
                camLat = targetLat
                camLng = targetLng
                val dh = (((heading - camHdg) % 360f) + 540f) % 360f - 180f  // shortest arc
                camHdg += dh * a.toFloat()
            }
        }
        // Lock the dash marker to the smoothed centre (map slides under it).
        frameRiderLat = if (rider != null) camLat else null
        frameRiderLng = if (rider != null) camLng else null
        // Drive the dynamic frame rate: full speed while moving/turning, throttle when idle.
        val movedM = if (camInit) GeoPoint.distMeters(GeoPoint(prevLat, prevLng), GeoPoint(camLat, camLng)) else 0.0
        camMoving = movedM > 0.25 || (loc?.speed ?: 0f) > 0.8f

        val centerLat = if (haveTarget) camLat else 0.0
        val centerLng = if (haveTarget) camLng else 0.0
        val camHeading = if (haveTarget) camHdg else heading

        if (render) {
            preparedFrame = MapRenderer.Frame(centerLat = centerLat, centerLng = centerLng, zoom = zoom,
                panX = panX, panY = panY, headingUp = headingUp && loc != null, heading = camHeading,
                riderLat = frameRiderLat, riderLng = frameRiderLng, destLat = dLat, destLng = dLng,
                destName = _ui.value.destinationName, route = r?.geometry ?: emptyList(),
                gpsWeak = gpsStatus == GpsStatus.WEAK, gpsLost = gpsStatus == GpsStatus.LOST,
                darkTheme = _ui.value.mapDark, radars = if(_ui.value.radarsEnabled) radarDisplay else RadarDisplay(),
                 radarAlertStyle = _ui.value.radarAlertStyle)
        }
    }

    /**
     * Reroute when off the line for >5 s (12 s cooldown between attempts). Routes from
     * the live GPS position to the saved destination and swaps the polyline in. Needs
     * internet — available now because only the dash sockets are bound to the dash WiFi.
     */
    private fun maybeReroute(offRoute: Boolean, loc: android.location.Location?) {
        val dLat = destLat; val dLng = destLng
        if (!offRoute || loc == null || dLat == null || dLng == null) { offRouteSince = 0L; return }
        val now = System.currentTimeMillis()
        if (offRouteSince == 0L) offRouteSince = now
        if (now - offRouteSince < 1_500L || now - lastRerouteAt < 5_000L || rerouting) return
        lastRerouteAt = now
        rerouting = true
        val generation = navigationGeneration
        _ui.update { it.copy(recalculating = true) }
        rerouteJob = viewModelScope.launch {
            try {
                val replacement = Router.route(GeoPoint(loc.latitude, loc.longitude), GeoPoint(dLat, dLng))
                if (!isActive || generation != navigationGeneration) return@launch
                if (replacement != null) {
                    route = replacement
                    progressM = 0.0
                    offRouteSince = 0L
                    smoothEtaSec = 0.0; etaArrivalMs = 0L
                    voice.resetTrip()
                    _ui.update { it.copy(hasRoute = true, routePoints = replacement.geometry) }
                    // Visible tiles take priority; no route-wide bulk prefetch on deviation.
                }
            } finally {
                if (generation == navigationGeneration) {
                    rerouting = false
                    _ui.update { it.copy(recalculating = false) }
                }
            }
        }
    }

    private fun drawProjection(canvas: Canvas, frame: MapRenderer.Frame?, reduced: Boolean) {
        if(currentVideoTestMode()==2) {
            canvas.drawColor(android.graphics.Color.rgb(24,31,39))
            val x=canvas.width/2f; val y=canvas.height/2f
            val phase=(android.os.SystemClock.elapsedRealtime()%2000L)/2000.0
            dashboardText.color=android.graphics.Color.WHITE; dashboardText.textSize=17f
            canvas.drawText("Teste de vídeo",x,y-55f,dashboardText)
            dashboardText.textSize=13f
            canvas.drawText("Observe o ponto em movimento",x,y+66f,dashboardText)
            dashboardBg.color=android.graphics.Color.rgb(65,80,97)
            canvas.drawCircle(x,y,37f,dashboardBg)
            dashboardText.color=android.graphics.Color.rgb(112,220,139)
            val a=phase*2.0*Math.PI
            canvas.drawCircle(x+32f*kotlin.math.cos(a).toFloat(),y+32f*kotlin.math.sin(a).toFloat(),9f,dashboardText)
            dashboardBg.color=0xE61A2129.toInt()
            return
        }
        if (frame == null || (frame.riderLat == null && frame.destLat == null)) {
            canvas.drawColor(android.graphics.Color.rgb(24,31,39))
            dashboardText.color = android.graphics.Color.WHITE
            dashboardText.textSize = 17f
            canvas.drawText("Aguardando GPS", canvas.width/2f, canvas.height/2f, dashboardText)
            return
        }
        val vp = com.example.opendash.dash.video.ProjectionLayout.viewport(canvas.width, canvas.height, reduced)
        if (reduced) canvas.drawColor(android.graphics.Color.BLACK)
        val save = canvas.save()
        canvas.translate(vp.left,vp.top)
        canvas.scale(vp.scale,vp.scale)
        canvas.clipRect(0f,0f,canvas.width.toFloat(),canvas.height.toFloat())
        mapRenderer.draw(canvas, frame)
        if(currentVideoTestMode()>=3) {
            val x=canvas.width/2f
            dashboardText.textSize=13f
            dashboardText.color=android.graphics.Color.WHITE
            canvas.drawRoundRect(x-65f,42f,x+65f,65f,7f,7f,dashboardBg)
            canvas.drawText("SIMULAÇÃO "+(if(currentVideoTestMode()==3) "C" else "D")+" · "+_ui.value.trialSeconds+"s",x,58f,dashboardText)
        } else drawMapStatus(canvas,canvas.width)
        canvas.restoreToCount(save)
    }

    private val dashboardBg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE61A2129.toInt()
    }
    private val dashboardText = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textAlign = android.graphics.Paint.Align.CENTER
        isFakeBoldText = true
    }
    // Draw only the navigation status; the instrument cluster owns the tachometer.
    private fun drawMapStatus(canvas: Canvas, width: Int) {
        if (!_ui.value.recalculating) return
        val x = width / 2f
        val y = if (gpsStatus == GpsStatus.GOOD) 48f else 78f
        dashboardText.color = android.graphics.Color.WHITE
        dashboardText.textSize = 12f
        canvas.drawRoundRect(x-62f, y+10f, x+62f, y+30f, 7f, 7f, dashboardBg)
        canvas.drawText("Recalculando rota", x, y+24f, dashboardText)
    }

    private val callOverlayBackground by lazy {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xDD0B0D0E.toInt()
        }
    }
    private val callOverlayTitle by lazy {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }
    private val callOverlayLabel by lazy {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF2A93B.toInt()
            textSize = 10f
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }

    private fun drawCallOverlay(canvas: Canvas, width: Int, height: Int) {
        val call = CallInfoProvider.incomingCall.value ?: return
        if (!call.incoming) return
        val centerX = width / 2f
        val centerY = height / 2f
        val halfWidth = height * 0.30f
        canvas.drawRoundRect(
            centerX - halfWidth,
            centerY - 27f,
            centerX + halfWidth,
            centerY + 27f,
            10f,
            10f,
            callOverlayBackground,
        )
        val caller = if (call.caller.length > 16) call.caller.take(15) + "..." else call.caller
        canvas.drawText(caller, centerX, centerY - 2f, callOverlayTitle)
        canvas.drawText("UP answer | DOWN reject", centerX, centerY + 17f, callOverlayLabel)
    }

    // ── Monotonic route-progress tracker ────────────────────────────────────
    // Snapping to the GLOBALLY nearest segment makes the remaining distance flicker
    // (a winding route can pass near the start again, so it jumps to ~straight-line).
    // Instead we advance progress along the route, searching a window AHEAD of where
    // we already are, only re-acquiring globally if we're clearly off-route.
    @Volatile private var progressM = 0.0

    private data class NavState(
        val remainingM: Double, val nextTurnM: Double, val heading: Float, val offRoute: Boolean,
        val snapped: GeoPoint, val snapDist: Double,
        val nextManeuver: com.example.opendash.dash.nav.Maneuver?,
    )

    private data class Match(val cum: Double, val dist: Double, val bearing: Float, val proj: GeoPoint)

    private fun trackProgress(r: Route, pos: GeoPoint): NavState {
        val geom = r.geometry
        val cum = r.cumulative

        fun search(lo: Double, hi: Double): Match {
            var bestDist = Double.MAX_VALUE; var bestCum = progressM; var bestBearing = 0f; var bestProj = pos
            val hit = cum.binarySearch(lo)
            val start = (if (hit >= 0) hit-1 else -hit-2).coerceIn(0, geom.size-2)
            for (i in start until geom.size - 1) {
                if (cum[i] > hi) break
                if (cum[i + 1] < lo) continue
                val (proj, t) = GeoPoint.projectOnSegment(pos, geom[i], geom[i + 1])
                val d = GeoPoint.distMeters(pos, proj)
                if (d < bestDist) {
                    bestDist = d
                    bestCum = cum[i] + (cum[i+1] - cum[i]) * t
                    bestBearing = GeoPoint.bearing(geom[i], geom[i + 1]).toFloat()
                    bestProj = proj
                }
            }
            return Match(bestCum, bestDist, bestBearing, bestProj)
        }

        var m = search(progressM - 60.0, progressM + 1000.0)
        if (m.dist > 80.0) {
            val g = search(0.0, r.totalMeters) // off-window → re-acquire globally
            if (g.dist < m.dist) m = g
        }
        progressM = maxOf(progressM - 25.0, m.cum) // mostly forward, tolerate small GPS slide

        val remaining = (r.totalMeters - progressM).coerceAtLeast(0.0)
        val nextMan = r.maneuvers.firstOrNull {
            it.cumulativeMeters > progressM + 1.0 && it.type != com.example.opendash.dash.nav.ManeuverType.DEPART
        }
        val nextTurn = nextMan?.let { (it.cumulativeMeters - progressM).coerceAtLeast(0.0) } ?: remaining
        return NavState(remaining, nextTurn, m.bearing, m.dist > 70.0, m.proj, m.dist, nextMan)
    }

    private fun updateThermal() {
        val status = runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val label = when (status) {
            PowerManager.THERMAL_STATUS_NONE, PowerManager.THERMAL_STATUS_LIGHT -> "OK"
            PowerManager.THERMAL_STATUS_MODERATE -> "Warm"
            PowerManager.THERMAL_STATUS_SEVERE, PowerManager.THERMAL_STATUS_CRITICAL -> "Hot"
            else -> "Throttling"
        }
        if (label != _ui.value.thermal) _ui.update { it.copy(thermal = label) }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** metres → (value, dash unit). <1 km → metres (0x30); else km×10 (0x10). */
    private fun toDashDistance(meters: Double): Pair<Int, Int> =
        if (meters < 1000.0) meters.toInt().coerceIn(0, 0xFFFF) to DashCommands.NAV_UNIT_METERS
        else (meters / 100.0).toInt().coerceIn(0, 0xFFFF) to DashCommands.NAV_UNIT_KM_TENTHS

    private fun fmtDist(m: Double): String =
        if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000.0)

    private fun angleDelta(first: Float, second: Float): Float {
        val delta = (((first - second) % 360f) + 540f) % 360f - 180f
        return kotlin.math.abs(delta)
    }

    private fun teardown() {
        navigationGeneration++
        initialRouteJob?.cancel(); rerouteJob?.cancel(); rerouting = false
        _ui.update { it.copy(recalculating = false, effectiveFps = 0f, decodedFps = 0f, activeFps = 0, targetFps = 0, fpsNotice = null, nativeOnly = false, projectionPaused = false, nativeDisplayMode = "Desconhecido") }
        streamJob?.cancel()
        stopMediaForwarding()
        // Encoder is owned and released by its stream coroutine, never concurrently here.
        preparedFrame = null
        idleRenderer.release()
    }

    private fun startMediaForwarding() {
        mediaInfo.start()
        mediaObserveJob?.cancel()
        mediaObserveJob = viewModelScope.launch {
            launch {
                mediaInfo.nowPlaying.collect { media ->
                    session.updateNowPlaying(
                        media?.title,
                        media?.album.orEmpty(),
                        media?.artist.orEmpty(),
                    )
                }
            }
            launch {
                CallInfoProvider.incomingCall.collect { call ->
                    session.updateCall(call?.caller)
                }
            }
        }
    }

    private fun stopMediaForwarding() {
        mediaObserveJob?.cancel()
        mediaObserveJob = null
        mediaInfo.stop()
        session.updateNowPlaying(null, "", "")
        session.updateCall(null)
    }

    private fun answerCall(call: IncomingCall) {
        val handled = call.answerIntent?.let { runCatching { it.send() }.isSuccess } ?: false
        if (!handled) callController.answer()
    }

    private fun endCall(call: IncomingCall) {
        val handled = call.declineIntent?.let { runCatching { it.send() }.isSuccess } ?: false
        if (!handled) callController.hangup()
    }

    override fun onCleared() {
        batteryMonitor.finish()
        super.onCleared()
        stopRecording()        // save the in-progress ride if the app is closed mid-session
        teardown()
        session.disconnect()
        wifiManager.disconnect()
        location.stop()
        voice.shutdown()
    }
}
