package com.example.opendash.dash

import com.example.opendash.dash.protocol.DashCommands
import com.example.opendash.dash.protocol.K1GPacket
import com.example.opendash.dash.protocol.NativeDisplayMode
import com.example.opendash.util.DebugLog
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DashState { IDLE, CONNECTING, AUTHENTICATING, READY, STREAMING, ERROR }

/**
 * Tripper Dash session, sequenced to match better-dash (tripper_app_like_nav.py):
 *   1. Open sockets (RX :2002 bound first).
 *   2. Send initial burst on :2000 (includes q3c.e request-auth).
 *   3. RX loop ingests 07 00 / 07 03 → sends q3c.d → waits for 07 01 01.
 *   4. Nav entry: route-card ×4 → projectionFrame → z2 (once) → route-card.
 *   5. Start RTP + 4 Hz projection heartbeat + 1 Hz route-card keep-alive.
 * The RX loop runs the WHOLE time, answering auth, 09 06 IDR-decoded acks,
 * and 09 00 button events.
 */
class DashSession(private val scope: CoroutineScope) {
    companion object {
        private const val TAG           = "DashSession"
        private const val AUTH_TIMEOUT  = 15_000L
        private const val BURST_PAUSE   = 20L
        private const val PROJ_HB_MS     = 250L   // 4 Hz
        private const val ROUTE_CARD_MS  = 1_000L // 1 Hz keep-alive
        private const val HOSTNAME       = "OpenDash"
    }

    private val _state = MutableStateFlow(DashState.IDLE)
    val state = _state.asStateFlow()

    @Volatile private var socket: DashSocket? = null
    @Volatile var connectionGeneration = 0L
        private set
    @Volatile private var lastDecodedAt = -1L
    val lastFrameConfirmationMs: Long get() = lastDecodedAt
    private var auth: DashAuth? = null
    @Volatile private var authConfirmed = false
    @Volatile private var authRetries = 0

    var onButton: ((Byte) -> Unit)? = null
    var onError:  ((String) -> Unit)? = null
    // Opt-in compatibility experiment; initial authentication is unchanged.
    @Volatile var respectNativeMode = false
    @Volatile var nativeOnly = false
        private set
    @Volatile private var routeOpening = false
    private var routeTransitionJob: Job? = null
    @Volatile var nativeDisplayMode = NativeDisplayMode.UNKNOWN
        private set
    @Volatile var projectionPaused = false
        private set
    private val projectionLock = Any()
    @Volatile var projectionRevision = 0L
        private set
    // Read-only count of existing decoded-frame notifications; no wire changes.
    private val decodedCount = java.util.concurrent.atomic.AtomicLong(0)
    val decodedFrames: Long get() = decodedCount.get()
    val ackIntervals = com.example.opendash.dash.video.FrameIntervalWindow()
    @Volatile private var connectionDecodedStart = 0L

    @Volatile var destinationName: String = "OpenDash"

    private var sessionJob: Job? = null
    private var rxJob: Job? = null
    private var projHbJob: Job? = null
    private var routeCardJob: Job? = null
    private var heartbeatJob: Job? = null
    private var navInfoJob: Job? = null
    private var mediaInfoJob: Job? = null

    @Volatile private var mediaTitle: String? = null
    @Volatile private var mediaAlbum = ""
    @Volatile private var mediaArtist = ""
    @Volatile private var callerName: String? = null

    fun updateNowPlaying(title: String?, album: String, artist: String) {
        mediaTitle = title?.takeIf { it.isNotBlank() }
        mediaAlbum = album
        mediaArtist = artist
    }

    fun updateCall(caller: String?) {
        callerName = caller?.takeIf { it.isNotBlank() }
    }

    // Live nav-info pushed to the dash bubble at ~1 Hz (set by NavEngine output).
    @Volatile private var navManeuver = DashCommands.NAV_MANEUVER_CONTINUE
    @Volatile private var navPrimaryDist = 0
    @Volatile private var navPrimaryUnit = DashCommands.NAV_UNIT_METERS
    @Volatile private var navTotalDist = 0
    @Volatile private var navTotalUnit = DashCommands.NAV_UNIT_METERS
    @Volatile private var navEta: String? = null
    @Volatile private var navActive = false
    @Volatile private var navChromeEnabled = false

    /** Push the latest turn-by-turn figures; sent to the dash at 1 Hz. */
    fun updateNavInfo(
        maneuver: Int, primaryDist: Int, primaryUnit: Int,
        totalDist: Int, totalUnit: Int, etaHHMM: String? = null,
    ) = synchronized(projectionLock) {
        if (!navChromeEnabled || destinationName == "OpenDash") return@synchronized
        navManeuver = maneuver
        navPrimaryDist = primaryDist
        navPrimaryUnit = primaryUnit
        navTotalDist = totalDist
        navTotalUnit = totalUnit
        navEta = etaHHMM
        navActive = true
    }

    /**
     * Route card with the LIVE nav figures patched in. The template's captured
     * values (7.9 km / glyph 0x3C / ETA 03:03) must never reach the dash once
     * real guidance is running — the card repeats at 1 Hz and would stomp the
     * activeNavPacket numbers every second.
     */
    private fun liveRouteCard(projectionOn: Boolean): ByteArray =
        if (navActive) DashCommands.routeCard(
            destinationName, projectionOn,
            maneuver = navManeuver,
            primaryUnit = navPrimaryUnit,
            totalDist = navTotalDist,
            totalUnit = navTotalUnit,
            etaHHMM = navEta,
        )
        else DashCommands.routeCard(destinationName, projectionOn)

    // ── Public API ────────────────────────────────────────────────────────

    @Synchronized
    fun connect(ssid: String, network: android.net.Network? = null) {
        if (_state.value != DashState.IDLE && _state.value != DashState.ERROR) return
        DebugLog.i(TAG) { "connect() — ssid='$ssid' network=$network" }
        val old = sessionJob
        old?.cancel()
        val generation = ++connectionGeneration
        _state.value = DashState.CONNECTING
        sessionJob = scope.launch(Dispatchers.IO) {
            old?.join()
            ensureActive()
            runSession(ssid, network, generation)
        }
    }

    @Synchronized
    fun startStreaming() {
        if (_state.value != DashState.READY) return
        _state.value = DashState.STREAMING
        // Projection heartbeat is always needed. Route-card/nav-info keepalives are
        // only for active navigation; idle wallpaper mode should stay chrome-free.
        launchProjectionHeartbeat()
        launchRouteCardKeepAlive()
        launchNavInfo()
        launchMediaInfo()
        // Finish ordinary projection startup before accepting a pause.
    }

    /** Live diagnostic: never change authentication or initial projection startup. */
    fun setNativeOnlyLive(enabled: Boolean): Boolean = synchronized(projectionLock) {
        val sock = socket ?: return@synchronized false
        if (_state.value != DashState.STREAMING || routeOpening) return@synchronized false
        nativeOnly = enabled
        if (enabled != projectionPaused) {
            if (enabled) {
                projectionPaused = true
                projectionRevision++
                sock.send(DashCommands.projectionStop())
                sock.send(DashCommands.projectionOff())
                if (navChromeEnabled) sock.send(liveRouteCard(projectionOn = false))
            } else {
                sock.send(DashCommands.projectionFrame())
                sock.send(DashCommands.projectionOn())
                if (navChromeEnabled) sock.send(liveRouteCard(projectionOn = true))
                projectionRevision++
                projectionPaused = false
            }
        }
        true
    }

    @Volatile var trial:com.example.opendash.dash.video.TrialLog?=null
    fun sendRtp(packet: ByteArray):Boolean =
        !projectionPaused && !routeOpening && socket?.sendRtp(packet)==true

    // Inbound mode signal comes from the physical dash, never a guessed RPM.
    // The experimental transition only uses existing, display-only commands.
    private fun handleNativeDisplayMode(mode: NativeDisplayMode, sock: DashSocket) {
        nativeDisplayMode = mode
        if (!respectNativeMode || nativeOnly || _state.value != DashState.STREAMING || decodedFrames == connectionDecodedStart) return
        synchronized(projectionLock) {
            if (sock !== socket || _state.value != DashState.STREAMING) return
            val pause = mode == NativeDisplayMode.ANALOG
            if (pause == projectionPaused) return
            if (pause) {
                projectionPaused = true
                projectionRevision++
                sock.send(DashCommands.projectionStop())
                sock.send(DashCommands.projectionOff())
            } else {
                sock.send(DashCommands.projectionFrame())
                sock.send(DashCommands.projectionOn())
                if (navChromeEnabled && !routeOpening) sock.send(liveRouteCard(projectionOn = true))
                projectionRevision++
                projectionPaused = false
            }
        }
    }

    fun updateRouteCard(name: String) = synchronized(projectionLock) {
        val previousChrome = navChromeEnabled
        destinationName = name.ifBlank { "OpenDash" }
        navActive = false
        navChromeEnabled = destinationName != "OpenDash"
        val sock = socket ?: return@synchronized
        if (_state.value != DashState.READY && _state.value != DashState.STREAMING) return@synchronized
        routeTransitionJob?.cancel()
        if (navChromeEnabled) {
            // Free map -> guidance previously sent only a route card. Enter the
            // known navigation sequence so the cluster can establish its native UI.
            if (!previousChrome || routeOpening) {
                routeOpening = true
                routeTransitionJob = scope.launch(Dispatchers.IO) {
                    try {
                        enterNavMode(sock)
                    } finally {
                        if (sock === socket) routeOpening = false
                    }
                }
            } else synchronized(projectionLock) {
                sock.send(liveRouteCard(projectionOn = !projectionPaused))
            }
        } else {
            routeOpening = false
            routeTransitionJob = scope.launch(Dispatchers.IO) {
                synchronized(projectionLock) {
                    if (sock !== socket) return@launch
                    sock.send(DashCommands.projectionStop())
                    sock.send(DashCommands.projectionOff())
                    sock.send(DashCommands.routeCard("", projectionOn = false))
                    if (!projectionPaused) {
                        sock.send(DashCommands.projectionFrame())
                        sock.send(DashCommands.projectionOn())
                        projectionRevision++
                    }
                }
            }
        }
    }

    @Synchronized
    fun disconnect(sendStop: Boolean = true) {
        connectionGeneration++
        lastDecodedAt = -1L
        // Cancel the session coroutine FIRST so it can't race past auth and flip state to
        // READY after we tear down (which would re-trigger streaming on a dead socket).
        sessionJob?.cancel() // keep reference so a new session can join the old startup
        routeTransitionJob?.cancel(); routeTransitionJob = null
        routeOpening = false
        rxJob?.cancel(); projHbJob?.cancel(); routeCardJob?.cancel(); heartbeatJob?.cancel()
        navInfoJob?.cancel(); mediaInfoJob?.cancel()
        navActive = false
        navChromeEnabled = false
        nativeOnly = false
        projectionPaused = false
        nativeDisplayMode = NativeDisplayMode.UNKNOWN
        socket?.let {
            if (sendStop) {
                runCatching { it.send(DashCommands.projectionStop()) }
                runCatching { it.send(DashCommands.projectionOff()) }
            }
            it.close()
        }
        socket = null
        _state.value = DashState.IDLE
        DebugLog.i(TAG) { "Disconnected" }
    }

    // ── Internal ──────────────────────────────────────────────────────────

    private suspend fun runSession(ssid: String, network: android.net.Network?, generation: Long) {
        try {
            val sock = synchronized(this) {
                if (generation != connectionGeneration) return
                DashSocket(network).also { socket = it }
            }
            synchronized(this) {
            if (generation != connectionGeneration || socket !== sock) return
            nativeOnly = false
            projectionPaused = false
            ackIntervals.reset()
            connectionDecodedStart = decodedFrames
            lastDecodedAt = -1L
            navChromeEnabled = destinationName != "OpenDash"
            navActive = false
            routeOpening = false
            nativeDisplayMode = NativeDisplayMode.UNKNOWN
            auth = DashAuth(ssid)
            authConfirmed = false
            authRetries = 0

            // RX loop MUST be running before the burst (early pubkey + no ICMP).
            launchReceiveLoop(sock)
            // 1 Hz status heartbeat throughout the session.
            launchStatusHeartbeat(sock)

            _state.value = DashState.AUTHENTICATING
            }
            DebugLog.i(TAG) { "Sending initial burst…" }
            for (pkt in DashCommands.initialBurst(HOSTNAME)) {
                sock.send(pkt)
                delay(BURST_PAUSE)
            }

            DebugLog.i(TAG) { "Waiting up to ${AUTH_TIMEOUT}ms for auth (07 01 01)…" }
            val deadline = System.currentTimeMillis() + AUTH_TIMEOUT
            while (!authConfirmed && System.currentTimeMillis() < deadline) delay(100)

            if (!authConfirmed) {
                fail("Wi-Fi conectado, mas o painel não confirmou a autenticação.", generation)
                return
            }
            DebugLog.i(TAG) { "Authenticated ✓" }

            if (navChromeEnabled) enterNavMode(sock) else enterIdleProjectionMode(sock)
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (generation == connectionGeneration && socket === sock) _state.value = DashState.READY
            }
            DebugLog.i(TAG) { "READY ✓" }

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e(TAG, { "Session error" }, e)
            fail("${e.javaClass.simpleName}: ${e.message}", generation)
        }
    }

    /**
     * Nav entry in the exact phone order (nav_open_ok.pcap):
     *   route-card ×4 (establishes destination) → projectionFrame
     *   → z2 once → route-card confirmation.
     */
    private suspend fun enterNavMode(sock: DashSocket) {
        sock.send(DashCommands.navContext()); delay(40)
        sock.send(DashCommands.emptyLists()); delay(40)

        repeat(4) {
            sock.send(DashCommands.routeCard(destinationName, projectionOn = false))
            delay(if (it < 1) 100 else 500)
        }
        synchronized(projectionLock) {
            if (!projectionPaused) sock.send(DashCommands.projectionFrame())
        }
        delay(60)
        sock.send(DashCommands.navPlaceholder()); delay(10)
        sock.send(DashCommands.navStart()); delay(40)                 // z2, ONCE
        synchronized(projectionLock) {
            // Same navigation data in either mode, but never re-enable video
            // when the rider selected native instruments.
            sock.send(DashCommands.routeCard(destinationName, projectionOn = !projectionPaused))
            if (!projectionPaused) projectionRevision++
        }
        DebugLog.i(TAG) { "Nav mode kick sent" }
    }

    /**
     * Idle wallpaper mode: open projection without route-card/nav-start chrome.
     * Active navigation still uses [enterNavMode] unchanged.
     */
    private suspend fun enterIdleProjectionMode(sock: DashSocket) {
        sock.send(DashCommands.projectionFrame()); delay(60)
        sock.send(DashCommands.projectionOn()); delay(40)
        DebugLog.i(TAG) { "Idle projection kick sent" }
    }

    private fun launchReceiveLoop(sock: DashSocket) {
        rxJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val pkt = try {
                    sock.receive()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Link dropped (EBADF/ENETUNREACH) — end the loop cleanly instead of
                    // crashing the app; DashWifiManager handles reconnect.
                    DebugLog.w(TAG) { "RX loop stopped — socket error: ${e.message}" }
                    if (socket === sock) fail("Conexão com o painel perdida.", expectedSocket = sock)
                    break
                } ?: continue
                if (socket !== sock || !isActive) break
                dispatchIncoming(pkt, sock)
            }
        }
    }

    private fun dispatchIncoming(pkt: ByteArray, sock: DashSocket) {
        val tlvs = K1GPacket.parseIncoming(pkt)
        // Dump the full raw packet for anything that ISN'T just the per-frame decode
        // acks (09 06 55 / 09 04 55) — those fire ~8×/s and would drown the log. This
        // captures joystick events, telemetry, and any unknown TLV in full hex so a
        // single `adb logcat -s DashSession` session is enough to reverse the protocol.
        val onlyAcks = tlvs.isNotEmpty() && tlvs.all {
            it.type == 0x09 && (it.sub == 0x06 || it.sub == 0x04) &&
                it.value.firstOrNull()?.toInt() == 0x55
        }
        if (!onlyAcks) DebugLog.i(TAG) { "RX RAW (${pkt.size}B): ${pkt.toHexFull()}" }
        for (tlv in tlvs) {
            // ── Auth (07 xx) ──
            if (tlv.type == 0x07) {
                when (val ev = auth?.ingest(tlv)) {
                    is AuthEvent.SendKey -> {
                        DebugLog.i(TAG) { "Got RSA pubkey — sending q3c.d" }
                        sock.send(ev.packet)
                    }
                    AuthEvent.Confirmed -> { authConfirmed = true }
                    AuthEvent.Rejected -> {
                        authRetries++
                        DebugLog.w(TAG) { "Auth rejected — retry #$authRetries" }
                        auth?.reset()
                        if (authRetries <= 5) sock.send(DashCommands.authRequest())
                    }
                    else -> {}
                }
                continue
            }
            // ── 09 06 55: per-IDR frame-decoded notify → mandatory q3c.L2 ──
            if (tlv.type == 0x09 && tlv.sub == 0x06 &&
                tlv.value.firstOrNull()?.toInt() == 0x55
            ) {
                sock.send(DashCommands.frameDecodedIdr())
                lastDecodedAt = android.os.SystemClock.elapsedRealtime()
                decodedCount.incrementAndGet()
                ackIntervals.record(lastDecodedAt)
                trial?.ack(lastDecodedAt)
                continue
            }
            // ── 09 04 55: P-frame decoded → q3c.K2 ──
            if (tlv.type == 0x09 && tlv.sub == 0x04 &&
                tlv.value.firstOrNull()?.toInt() == 0x55
            ) {
                sock.send(DashCommands.frameDecodedP())
                lastDecodedAt = android.os.SystemClock.elapsedRealtime()
                decodedCount.incrementAndGet()
                ackIntervals.record(lastDecodedAt)
                trial?.ack(lastDecodedAt)
                continue
            }
            // Official APK: 09 07 55/AA selects analog/digital.
            NativeDisplayMode.fromEvent(tlv.type, tlv.sub, tlv.value)?.let { mode ->
                handleNativeDisplayMode(mode, sock)
            }
            if (tlv.type == 0x09 && tlv.sub == 0x07) continue
            // ── 09 00: button / joystick event → echo ack + notify UI ──
            if (tlv.type == 0x09 && tlv.sub == 0x00 && tlv.value.isNotEmpty()) {
                val btn = tlv.value.last()  // 0900 0001 <code>
                DebugLog.i(TAG) { "JOYSTICK 09 00 → code 0x${(btn.toInt() and 0xFF).toString(16).uppercase()}  full=${tlv.value.toHexFull()}" }
                // Official recenter handler sends this display command before the echo ACK.
                if (respectNativeMode && (btn.toInt() and 0xff) == 0x15) {
                    sock.send(K1GPacket.build(K1GPacket.tlv(0x06, 0x0C, 0x30)))
                }
                sock.send(DashCommands.buttonAck(btn))
                scope.launch(Dispatchers.Main) { onButton?.invoke(btn) }
                continue
            }
            // Native instruments are owned by the cluster; do not decrypt or retain ECU data.
            if (tlv.type == 0x0F || tlv.type == 0x0C) continue
            // Log every OTHER incoming event (e.g. joystick in nav view, or the dash's
            // 'exit navigation' selection) in FULL so its TLV can be identified + mapped.
            DebugLog.i(TAG) { "DASH EVENT type=0x%02X sub=0x%02X (%dB) val=%s"
                .format(tlv.type, tlv.sub, tlv.value.size, tlv.value.toHexFull()) }
        }
    }

    private fun launchStatusHeartbeat(sock: DashSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            var n = 0
            while (isActive && socket === sock) {
                // Frame ACKs are diagnostic only; absence of ACKs does not prove loss of link.
                runCatching { sock.send(DashCommands.heartbeat()) }
                // Keep the dash clock correct — it only shows what the phone feeds it.
                if (n++ % 30 == 0) runCatching { sock.send(DashCommands.timeSync()) }
                delay(1_000)
            }
        }
    }

    private fun launchProjectionHeartbeat() {
        projHbJob?.cancel()
        projHbJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value == DashState.STREAMING) {
                synchronized(projectionLock) {
                    if (!projectionPaused && !routeOpening) socket?.send(DashCommands.projectionFrame())
                }
                delay(PROJ_HB_MS)
            }
        }
    }

    private fun launchRouteCardKeepAlive() {
        routeCardJob?.cancel()
        routeCardJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value == DashState.STREAMING) {
                synchronized(projectionLock) {
                    if (navChromeEnabled && !routeOpening) socket?.send(liveRouteCard(projectionOn = !projectionPaused))
                }
                delay(ROUTE_CARD_MS)
            }
        }
    }

    private fun launchNavInfo() {
        navInfoJob?.cancel()
        navInfoJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value == DashState.STREAMING) {
                synchronized(projectionLock) {
                    if (navChromeEnabled && navActive && !routeOpening) {
                        socket?.send(
                            DashCommands.activeNavPacket(
                                maneuver = navManeuver,
                                primaryDist = navPrimaryDist,
                                primaryUnit = navPrimaryUnit,
                                totalDist = navTotalDist,
                                totalUnit = navTotalUnit,
                                projectionOn = !projectionPaused,
                            )
                        )
                    }
                }
                delay(ROUTE_CARD_MS)
            }
        }
    }

    private fun launchMediaInfo() {
        mediaInfoJob?.cancel()
        mediaInfoJob = scope.launch(Dispatchers.IO) {
            var previousCaller: String? = null
            while (isActive && _state.value == DashState.STREAMING) {
                val caller = callerName
                when {
                    caller != null -> runCatching { socket?.send(DashCommands.callNotify(caller)) }
                    previousCaller != null -> runCatching { socket?.send(DashCommands.callClear()) }
                }
                previousCaller = caller
                mediaTitle?.let { title ->
                    runCatching {
                        socket?.send(DashCommands.nowPlaying(title, mediaAlbum, mediaArtist))
                    }
                }
                delay(ROUTE_CARD_MS)
            }
        }
    }

    @Synchronized
    private fun fail(msg: String, generation: Long = connectionGeneration, expectedSocket: DashSocket? = null) {
        if (generation != connectionGeneration || (expectedSocket != null && socket !== expectedSocket)) return
        DebugLog.e(TAG, { "ERROR — $msg" })
        connectionGeneration++
        lastDecodedAt = -1L
        sessionJob?.cancel()
        routeTransitionJob?.cancel(); routeOpening = false
        rxJob?.cancel(); heartbeatJob?.cancel(); mediaInfoJob?.cancel()
        projHbJob?.cancel(); routeCardJob?.cancel(); navInfoJob?.cancel()
        socket?.close(); socket = null
        _state.value = DashState.ERROR
        onError?.invoke(msg)
    }

    /** Full hex dump (no truncation) — used for protocol-capture logging. */
    private fun ByteArray.toHexFull(): String =
        joinToString(" ") { "%02X".format(it) }

}
