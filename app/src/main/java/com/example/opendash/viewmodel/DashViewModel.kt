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
import com.example.opendash.dash.map.Mercator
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
import com.example.opendash.media.CallController
import com.example.opendash.media.CallInfoProvider
import com.example.opendash.media.IncomingCall
import com.example.opendash.media.MediaInfoProvider
import com.example.opendash.util.DebugLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class ConnStage { OFFLINE, WIFI, AUTH, STREAMING, ERROR }
enum class GpsStatus { GOOD, WEAK, LOST }

data class DashUiState(
    val stage: ConnStage = ConnStage.OFFLINE,
    val frameCount: Int = 0,
    val effectiveFps: Float = 0f,
    val decodedFps: Float = 0f,
    val navigationNotice: String? = null,
    val frameWorkMs: Float = 0f,
    val gpsAgeMs: Long? = null,
    val requestedFps: Int = 4,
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
    val mapZoom: Int = 18,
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
    @Volatile private var selectedMode = FrameRateMode.fromFps(fpsPreferences.getInt("max_fps", 8))
    private val _ui = MutableStateFlow(DashUiState(requestedFps = selectedMode.maxFps,
        nativeModeEnabled = fpsPreferences.getBoolean("native_mode", false), nativeOnly = false))
    val ui = _ui.asStateFlow()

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
    private val powerManager = app.getSystemService(Application.POWER_SERVICE) as PowerManager
    private val mediaInfo = MediaInfoProvider(app)
    private val callController = CallController(app)

    private var encoder: DashEncoder? = null
    private var streamJob: Job? = null
    private var mediaObserveJob: Job? = null

    private var userWantsConnection = false

    // ── Navigation/map state read by the 4 fps frame loop ──
    @Volatile private var destLat: Double? = null
    @Volatile private var destLng: Double? = null
    @Volatile private var route: Route? = null
    @Volatile private var panX = 0f
    @Volatile private var panY = 0f
    @Volatile private var zoom = 18          // nav-level zoom on the dash (street-level default)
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
    private var frameBitmap: Bitmap? = null
    private var lastSignature = ""
    private var lastRedrawAt = 0L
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

        viewModelScope.launch {
            wifiManager.state.collect { ws ->
                when (ws.status) {
                    WifiConnStatus.CONNECTED -> {
                        refreshStage()
                        if (userWantsConnection &&
                            session.state.value in listOf(DashState.IDLE, DashState.ERROR)
                        ) {
                            delay(1_200)
                            // Re-check: the user may have hit Disconnect during the delay.
                            if (userWantsConnection &&
                                wifiManager.state.value.status == WifiConnStatus.CONNECTED &&
                                _ui.value.pendingPairingSsid == null
                            ) {
                                val ssid = _ui.value.ssid
                                if (ssid.isBlank() || ssid == dashConfig.ssidPrefix) {
                                    DebugLog.w("DashViewModel") { "session.connect() suppressed — SSID '$ssid' not yet resolved, waiting for onSsidResolved" }
                                } else {
                                    session.connect(ssid, wifiManager.network)
                                }
                            }
                        }
                    }
                    WifiConnStatus.ERROR -> { _ui.value = _ui.value.copy(errorMessage = ws.error); refreshStage() }
                    else -> refreshStage()
                }
            }
        }

        viewModelScope.launch {
            session.state.collect { state ->
                refreshStage()
                if (state == DashState.READY) startStream()
            }
        }

        session.onError = { msg -> _ui.value = _ui.value.copy(errorMessage = msg); refreshStage() }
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
            dash == DashState.ERROR || wifi == WifiConnStatus.ERROR -> ConnStage.ERROR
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
        session.respectNativeMode = _ui.value.nativeModeEnabled
        _ui.update { it.copy(nativeOnly = false, errorMessage = null) }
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
        lastSignature = ""
        lastRedrawAt = 0L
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
        lastSignature = ""   // force a redraw with no route line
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
    private fun changeZoom(delta: Int) {
        val previous = zoom
        val next = (previous + delta).coerceIn(11, 20)
        if (next == previous) return
        val factor = if (next > previous) 2f else 0.5f
        panX *= factor; panY *= factor
        zoom = next
        interactionUntil = android.os.SystemClock.elapsedRealtime() + 2_000L
        _ui.update { it.copy(mapZoom = next) }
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

    fun setNativeOnly(enabled: Boolean) {
        if (_ui.value.stage != ConnStage.STREAMING) return
        viewModelScope.launch(Dispatchers.IO) {
            val accepted = session.setNativeOnlyLive(enabled)
            _ui.update {
                if (accepted) it.copy(nativeOnly = enabled, errorMessage = null)
                else it.copy(errorMessage = "O mapa ainda está iniciando. Tente novamente com a moto parada.")
            }
        }
    }

    fun setNativeModeEnabled(enabled: Boolean) {
        fpsPreferences.edit().putBoolean("native_mode", enabled).apply()
        _ui.update { it.copy(nativeModeEnabled = enabled) }
        // The saved profile is applied at the next explicit connection.
    }

    fun setMaxFps(fps: Int) {
        selectedMode = FrameRateMode.fromFps(fps)
        fpsPreferences.edit().putInt("max_fps", selectedMode.maxFps).apply()
        _ui.update { it.copy(requestedFps = selectedMode.maxFps) }
    }

    private fun startStream() {
        val packetizer = RtpPacketizer { rtpPkt -> session.sendRtp(rtpPkt) }
        val nalProc    = NalProcessor { nal, _ ->
            packetizer.packetize(nal, endOfAU = true, wallClockMs = System.currentTimeMillis())
        }
        encodedFrames.set(0)
        val onEncoded: (ByteArray, Boolean) -> Unit = { annexB, _ ->
            nalProc.process(annexB)
            encodedFrames.incrementAndGet()
            // Atomic update: this runs on the encoder's callback thread, concurrent with the
            // frame loop's _ui writes — a plain copy() read-modify-write would drop updates.
            // Counters are published in diagnostic windows below.
        }
        encoder?.release()
        var activeMode = selectedMode
        fun prepareMode(mode: FrameRateMode): DashEncoder = DashEncoder(onEncoded, mode).also { it.prepare() }
        encoder = try {
            prepareMode(activeMode)
        } catch (e: Exception) {
            DebugLog.e("DashViewModel", { "Requested frame rate unavailable" }, e)
            activeMode = FrameRateMode.COMPATIBILITY
            runCatching { prepareMode(activeMode) }.getOrNull()
        }
        if (encoder == null) {
            disconnect()
            _ui.update { it.copy(errorMessage = "Não foi possível iniciar o codificador de vídeo.") }
            return
        }
        _ui.update { it.copy(activeFps = activeMode.maxFps, targetFps = 2,
            effectiveFps = 0f, decodedFps = 0f,
            fpsNotice = if (activeMode != selectedMode) "Modo não suportado pelo codificador; usando 4 FPS." else null) }

        frameBitmap = Bitmap.createBitmap(DashEncoder.WIDTH, DashEncoder.HEIGHT, Bitmap.Config.ARGB_8888)
        lastSignature = ""
        // Fresh camera so it snaps to the first fix instead of gliding from a stale spot.
        camInit = false; lastTickNs = 0L; lastFixTime = 0L; motion.reset(); lastTravelHeading = 0f

        session.startStreaming()
        // Map-only edition: do not subscribe to media or call notifications.
        if (route != null) location.location.value?.let { tiles.prefetch(it.latitude, it.longitude) }

        streamJob = viewModelScope.launch(Dispatchers.Default) {
            var lastPrefetch = 0L
            var failures = 0
            var fpsAt = android.os.SystemClock.elapsedRealtime()
            var fpsCount = 0
            var decodedAt = session.decodedFrames
            var lowAckWindows = 0
            var workTotal = 0L; var workCount = 0
            var lastProjectionRevision = session.projectionRevision
            // The loop must NEVER die silently: the session's heartbeats keep the dash
            // connected, so a dead frame loop = frozen map with the connection "up".
            while (isActive && session.state.value == DashState.STREAMING) {
                val frameStart = android.os.SystemClock.elapsedRealtime()
                try {
                    val paused = session.projectionPaused || session.nativeOnly
                    val revision = session.projectionRevision
                    if (revision != lastProjectionRevision) {
                        lastProjectionRevision = revision
                        lowAckWindows = 0
                        if (!paused) {
                            lastSignature = ""
                            // Recreate on resume if the hardware cannot request an IDR.
                            if (encoder == null || runCatching { encoder?.requestSyncFrame() }.isFailure) {
                                encoder?.release()
                                encoder = prepareMode(activeMode)
                            }
                        }
                    }
                    val modeLabel = when (session.nativeDisplayMode) {
                        com.example.opendash.dash.protocol.NativeDisplayMode.ANALOG -> "Analógico"
                        com.example.opendash.dash.protocol.NativeDisplayMode.DIGITAL -> "Digital"
                        else -> "Desconhecido"
                    }
                    _ui.update { it.copy(projectionPaused = paused, nativeDisplayMode = modeLabel, nativeOnly = session.nativeOnly) }
                    tick(render = !paused)
                    val bmp = frameBitmap
                    val enc = encoder
                    if (!paused && bmp != null && enc != null) {
                        enc.renderFrame { canvas -> canvas.drawBitmap(bmp, 0f, 0f, null) }
                        enc.drain()
                    }
                    failures = 0
                    // Warm the tile cache ahead of the rider every ~20 s.
                    val now = System.currentTimeMillis()
                    if (!session.projectionPaused && route != null && now - lastPrefetch > 60_000) {
                        lastPrefetch = now
                        location.location.value?.let { tiles.prefetch(it.latitude, it.longitude) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures++
                    DebugLog.e("DashViewModel", { "Frame loop error #$failures" }, e)
                    if (failures >= 3 && !session.nativeOnly) {
                        // MediaCodec is in an error state — rebuild the encoder so the
                        // stream recovers. The fresh encoder re-emits SPS/PPS, which the
                        // NAL processor bundles into the next IDR for the dash decoder.
                        runCatching { encoder?.release() }
                        activeMode = FrameRateMode.COMPATIBILITY
                        _ui.update { it.copy(activeFps = 4, fpsNotice = "Falha no vídeo; retornando para 4 FPS.") }
                        encoder = runCatching { prepareMode(activeMode) }
                            .onFailure { DebugLog.e("DashViewModel", { "Encoder rebuild failed" }, it) }
                            .getOrNull()
                        lastSignature = "" // force a full redraw on the next tick
                        failures = 0
                    }
                }
                // Dynamic pacing: buttery while moving, throttled when stopped (power).
                val now = android.os.SystemClock.elapsedRealtime()
                workTotal += (now-frameStart).coerceAtLeast(0L); workCount++
                if (now - fpsAt >= 2_000L) {
                    val count = encodedFrames.get()
                    val elapsed = now - fpsAt
                    val fps = (count - fpsCount) * 1000f / elapsed
                    val decoded = session.decodedFrames
                    val confirmed = (decoded - decodedAt) * 1000f / elapsed
                    fpsCount = count; fpsAt = now; decodedAt = decoded
                    val fastWindow = !session.projectionPaused && _ui.value.targetFps > 4
                    lowAckWindows = if (activeMode.maxFps > 4 && fastWindow && fps >= 4f && confirmed < fps * 0.45f) lowAckWindows + 1 else 0
                    if (lowAckWindows >= 3) {
                        // Reduce feed rate without altering control packets or restarting the dash session.
                        activeMode = FrameRatePolicy.lower(activeMode)
                        _ui.update { it.copy(activeFps = activeMode.maxFps, fpsNotice = "Limite de envio reduzido a ${activeMode.maxFps} FPS por baixas confirmações do painel.") }
                        lowAckWindows = 0
                    }
                    _ui.update { it.copy(effectiveFps = fps, decodedFps = confirmed, frameCount = count, frameWorkMs = workTotal.toFloat()/workCount.coerceAtLeast(1)) }
                    workTotal = 0L; workCount = 0
                }
                val fast = camMoving || now < interactionUntil
                val target = if (session.projectionPaused) 0 else FrameRatePolicy.target(activeMode, fast, _ui.value.thermal)
                if (target != _ui.value.targetFps) _ui.update { it.copy(targetFps = target) }
                // Deadline pacing: rendering time is part of the frame interval.
                delay((1000L / target.coerceAtLeast(1) - (now - frameStart)).coerceAtLeast(1L))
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
                if (arrivalCount >= 2) { finishNavigation(true); return@synchronized }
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

        // Publish nav figures to the phone UI.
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

        val monoNow = android.os.SystemClock.elapsedRealtime()
        if (monoNow - lastThermalCheck >= 2_000L) { updateThermal(); lastThermalCheck = monoNow }

        // ── Predictive, framerate-independent camera (CarPlay-smooth) ──
        // Interpolate only the visible map; routing above always uses raw fixes.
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
        val a = if (camInit) (1.0 - Math.exp(-dt / SMOOTH_TAU)) else 1.0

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

        if (!render) return@synchronized
        val sig = buildString {
            if (isIdleWallpaperMode()) {
                append("idle:${_ui.value.wallpaperPath}")
                append(_ui.value.wallpaperKind)
                append(_ui.value.wallpaperFit)
                append(_ui.value.wallpaperCropX)
                append(_ui.value.wallpaperCropY)
                append(_ui.value.wallpaperGalleryIndex)
                append(wallpaperFrameRevision)
            } else {
                append("nav"); append(gpsStatus); append(_ui.value.recalculating)
                append((loc?.speed?.times(3.6f) ?: 0f).toInt())
            }
            // High resolution (6 dp ≈ 0.1 m, 0.1° heading) so every smoothed step redraws
            // for buttery motion. Safe from standstill jitter because the camera is fed the
            // SMOOTHED position (which settles and stops), not raw GPS.
            append((centerLat * 1e6).toLong()); append(":"); append((centerLng * 1e6).toLong()); append(":")
            append(zoom); append(panX.toInt()); append(panY.toInt())
            append(if (headingUp) (camHeading * 10).toInt() else 0)
            append(remainingM?.let { (it / 100).toInt() } ?: -1) // 100 m resolution to avoid jitter
            append(if (r != null) System.identityHashCode(r) else 0)
            append(tiles.revision)
            append(CallInfoProvider.incomingCall.value?.takeIf { it.incoming }?.caller.orEmpty())
        }
        val now = System.currentTimeMillis()
        if (sig != lastSignature || now - lastRedrawAt > FORCE_REDRAW_MS) {
            lastSignature = sig
            lastRedrawAt = now
            redrawFrame(centerLat, centerLng, camHeading, remainingM)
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

    private fun redrawFrame(
        centerLat: Double, centerLng: Double, heading: Float, remainingM: Double?,
    ) {
        val bmp = frameBitmap ?: return
        val loc = location.location.value
        if (isIdleWallpaperMode()) {
            val canvas = Canvas(bmp)
            idleRenderer.draw(
                canvas,
                _ui.value.wallpaperPath,
                _ui.value.wallpaperKind,
                _ui.value.wallpaperCropX,
                _ui.value.wallpaperCropY,
                _ui.value.wallpaperFit,
            )
            drawCallOverlay(canvas, bmp.width, bmp.height)
            return
        }
        // Glanceable ETA — minutes remaining + a stable 12-hour arrival clock. Both come
        // from the smoothed estimate so they don't flicker every second.
        val mins = _ui.value.etaMinutes
        val arriving = mins != null && mins <= 0
        val etaPrimary = if (mins != null && etaArrivalMs > 0L) when {
            arriving   -> "Arriving"
            mins >= 60 -> "${mins / 60}h ${mins % 60}m"
            else       -> "$mins min"
        } else null
        // 12-hour arrival clock; hidden once arriving.
        val etaSecondary = if (etaPrimary != null && !arriving)
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(etaArrivalMs))
        else null
        val frame = MapRenderer.Frame(
            centerLat = centerLat,
            centerLng = centerLng,
            zoom = zoom,
            panX = panX,
            panY = panY,
            headingUp = headingUp && (loc != null),
            heading = heading,
            riderLat = frameRiderLat,
            riderLng = frameRiderLng,
            destLat = destLat,
            destLng = destLng,
            destName = _ui.value.destinationName,
            route = route?.geometry ?: emptyList(),
            maneuverText = null, // turn-by-turn maneuver banner removed
            remainingText = remainingM?.let { fmtDist(it) },
            // Top-down (heading-up) nav view. The 3D perspective tilt is DISABLED: warping
            // flat raster tiles via setPolyToPoly stretches the baked-in map labels and
            // skews the angle (you can't get true Google-Maps 3D without vector tiles).
            tilt3d = false,
            etaPrimary = etaPrimary,
            etaSecondary = etaSecondary,
            gpsWeak = gpsStatus == GpsStatus.WEAK,
            gpsLost = gpsStatus == GpsStatus.LOST,
        )
        val canvas = Canvas(bmp)
        if (!camInit && destLat == null && destLng == null) {
            canvas.drawColor(android.graphics.Color.rgb(24, 31, 39))
            dashboardText.color = android.graphics.Color.WHITE
            dashboardText.textSize = 17f
            canvas.drawText("Aguardando GPS", bmp.width / 2f, bmp.height / 2f, dashboardText)
        } else {
            mapRenderer.draw(canvas, frame)
            drawMapStatus(canvas, bmp.width)
        }
        drawCallOverlay(canvas, bmp.width, bmp.height)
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
        streamJob?.cancel(); streamJob = null
        stopMediaForwarding()
        encoder?.release(); encoder = null
        idleRenderer.release()
        frameBitmap?.recycle(); frameBitmap = null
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
        super.onCleared()
        stopRecording()        // save the in-progress ride if the app is closed mid-session
        teardown()
        session.disconnect()
        wifiManager.disconnect()
        location.stop()
        voice.shutdown()
    }
}
