package com.example.opendash.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.location.Geocoder
import android.location.LocationManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.opendash.data.SharedLocation
import com.example.opendash.dash.nav.GeoPoint
import com.example.opendash.dash.nav.Route
import com.example.opendash.dash.nav.Router
import com.example.opendash.util.LocationParser
import com.example.opendash.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RouteState(
    val destination: SharedLocation? = null,
    val isResolving: Boolean = false,
    val pendingNavigate: Boolean = false,
    val searchResults: List<SharedLocation> = emptyList(),
    val searchError: String? = null,
    // Real routing results
    val route: Route? = null,
    val alternatives: List<Route> = emptyList(),
    val selectedIndex: Int = 0,
    val routeError: String? = null,
    val routing: Boolean = false,
    val distanceText: String? = null,   // "218 km"
    val durationText: String? = null,   // "4h 50m"
    val etaText: String? = null,        // "13:32"
)

class RouteViewModel(app: Application) : AndroidViewModel(app) {
    private val TAG = "RouteViewModel"
    private val _state = MutableStateFlow(RouteState())
    val state = _state.asStateFlow()

    private var searchRequest = 0L
    private var routeRequest = 0L
    private var routeJob: kotlinx.coroutines.Job? = null
    private val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val repo = com.example.opendash.data.SyncRepository.get(app)

    private val _saved = MutableStateFlow<List<com.example.opendash.data.SavedLocation>>(emptyList())
    /** Saved destinations the rider can tap to load + navigate again. */
    val saved = _saved.asStateFlow()

    init {
        reloadSaved()
        // Reflect saves made locally OR synced in from another device.
        viewModelScope.launch { repo.revision.collect { reloadSaved() } }
    }

    private fun reloadSaved() = viewModelScope.launch {
        _saved.value = withContext(Dispatchers.IO) { repo.savedLocations() }
    }

    /** Save the current resolved destination so it can be reused. No-op without coords. */
    fun saveCurrentDestination(name: String, note: String = "") {
        val d = _state.value.destination ?: return
        val lat = d.lat ?: return
        val lng = d.lng ?: return
        viewModelScope.launch { withContext(Dispatchers.IO) { repo.addSaved(name.ifBlank { d.name }, lat, lng, note) } }
    }

    fun renameSaved(loc: com.example.opendash.data.SavedLocation, name: String, note: String) =
        viewModelScope.launch { withContext(Dispatchers.IO) { repo.renameSaved(loc, name, note) } }

    fun deleteSaved(loc: com.example.opendash.data.SavedLocation) =
        viewModelScope.launch { withContext(Dispatchers.IO) { repo.deleteSaved(loc) } }

    /** Load a saved destination into the route preview (compute route; stay on the page). */
    fun selectSaved(loc: com.example.opendash.data.SavedLocation) {
        searchRequest++; routeRequest++; routeJob?.cancel()
        _state.value = RouteState(
            destination = SharedLocation(name = loc.name, lat = loc.lat, lng = loc.lng),
            isResolving = false,
            pendingNavigate = false,
        )
        computeRoute(loc.lat, loc.lng)
    }

    fun searchDestination(query: String, worldwide: Boolean = false) {
        val name = query.trim()
        if (name.isBlank()) return
        val request = ++searchRequest
        routeRequest++; routeJob?.cancel()
        _state.value = RouteState(destination = SharedLocation(name = name), isResolving = true)
        viewModelScope.launch {
            val context = getApplication<Application>()
            val origin = if (worldwide) null else com.example.opendash.dash.nav.SearchLocation.resolve(context)
            val country = com.example.opendash.dash.nav.SearchLocation.country(context)
            val suggestions = com.example.opendash.dash.nav.DestinationSearch.search(name, origin, country, worldwide)
            val results = suggestions.ifEmpty { withContext(Dispatchers.IO) {
                try {
                    if (!Geocoder.isPresent()) emptyList() else
                        Geocoder(getApplication(), Locale.getDefault()).getFromLocationName(name, 5)
                            .orEmpty().filter { it.hasLatitude() && it.hasLongitude() && (worldwide || it.countryCode.equals(country, ignoreCase = true)) }
                            .map { a ->
                                SharedLocation(
                                    name = a.getAddressLine(0)?.takeIf { it.isNotBlank() } ?: name,
                                    lat = a.latitude, lng = a.longitude,
                                )
                            }.distinctBy { it.lat to it.lng }
                } catch (_: Exception) { emptyList<SharedLocation>() }
            } }
            val ranked = com.example.opendash.dash.nav.SearchRanking.prioritize(results, origin, worldwide)
            if (request != searchRequest || _state.value.destination?.name != name || !_state.value.isResolving) return@launch
            _state.value = RouteState(
                destination = SharedLocation(name = name),
                searchResults = ranked,
                searchError = if (ranked.isEmpty()) "Nenhum destino encontrado. Confira a internet e tente um endereço completo." else null,
            )
        }
    }

    fun chooseSearchResult(result: SharedLocation) {
        val lat = result.lat ?: return
        val lng = result.lng ?: return
        searchRequest++
        _state.value = RouteState(destination = result)
        computeRoute(lat, lng)
    }

    fun handleSharedText(text: String) {
        val request = ++searchRequest
        routeRequest++; routeJob?.cancel()
        val loc = LocationParser.parse(text)
        _state.value = RouteState(
            destination = loc,
            isResolving = loc.needsExpansion,
            pendingNavigate = true,
        )
        if (loc.lat != null && loc.lng != null) {
            computeRoute(loc.lat, loc.lng)
        } else if (loc.url != null) {
            viewModelScope.launch {
                val (urlCoords, resolvedName) = LocationParser.resolve(loc.url)
                val name = when {
                    loc.name.isNotBlank() && loc.name != "Loading…" -> loc.name
                    !resolvedName.isNullOrBlank() -> resolvedName
                    urlCoords != null -> "Dropped pin"
                    else -> "Shared location"
                }
                // Named places (e.g. "Third Wave Coffee, … Hyderabad") have no coords in
                // the URL — geocode the resolved address to get lat/lng.
                val coords = urlCoords ?: resolvedName?.let { geocode(it) }
                val resolved = loc.copy(
                    name = name, lat = coords?.first, lng = coords?.second, needsExpansion = false,
                )
                if (request != searchRequest) return@launch
                _state.value = _state.value.copy(destination = resolved, isResolving = false)
                if (coords != null) computeRoute(coords.first, coords.second)
                else DebugLog.w(TAG) { "No coords for '$name' (url+geocode both empty)" }
            }
        }
    }

    /** Geocode an address/place name to coordinates via the device's geocoder backend. */
    @Suppress("DEPRECATION")
    private suspend fun geocode(query: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
        try {
            if (!Geocoder.isPresent()) {
                DebugLog.w(TAG) { "No geocoder backend present" }
                return@withContext null
            }
            val results = Geocoder(getApplication(), Locale.getDefault()).getFromLocationName(query, 1)
            val a = results?.firstOrNull() ?: run {
                DebugLog.w(TAG) { "Geocoder: no result for '$query'" }
                return@withContext null
            }
            DebugLog.i(TAG) { "Geocoded '$query' → ${a.latitude},${a.longitude}" }
            a.latitude to a.longitude
        } catch (e: Exception) {
            DebugLog.w(TAG) { "Geocoder failed: ${e.message}" }
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun computeRoute(destLat: Double, destLng: Double) {
        routeJob?.cancel()
        val request = ++routeRequest
        val origin = runCatching {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull()
        if (origin == null) {
            _state.value = _state.value.copy(routing = false, routeError = "Sem posição GPS. Ative a localização e tente novamente.")
            return
        }
        _state.value = _state.value.copy(routing = true, routeError = null, route = null, alternatives = emptyList(), selectedIndex = 0)
        routeJob = viewModelScope.launch {
            val options = Router.alternatives(
                GeoPoint(origin.latitude, origin.longitude),
                GeoPoint(destLat, destLng),
            )
            if (request != routeRequest || _state.value.destination?.lat != destLat || _state.value.destination?.lng != destLng) return@launch
            val r = options.firstOrNull()
            _state.value = if (r != null) _state.value.copy(
                alternatives = options, selectedIndex = 0, routeError = null,
                route = r,
                routing = false,
                distanceText = fmtKm(r.totalMeters),
                durationText = fmtDuration(r.totalSeconds),
                etaText = fmtEta(r.totalSeconds),
            ) else _state.value.copy(routing = false, routeError = "Não foi possível calcular a rota. Confira a internet e tente novamente.")
        }
    }

    fun selectRoute(index: Int) {
        val r = _state.value.alternatives.getOrNull(index) ?: return
        _state.value = _state.value.copy(selectedIndex = index, route = r, distanceText = fmtKm(r.totalMeters), durationText = fmtDuration(r.totalSeconds), etaText = fmtEta(r.totalSeconds))
    }

    fun retryRoute() {
        val d = _state.value.destination ?: return
        val lat = d.lat ?: return; val lng = d.lng ?: return
        computeRoute(lat, lng)
    }

    fun onNavigated() { _state.value = _state.value.copy(pendingNavigate = false) }
    fun clear() { searchRequest++; routeRequest++; routeJob?.cancel(); _state.value = RouteState() }

    private fun fmtKm(m: Double) = if (m < 1000) "${m.toInt()} m" else "%.1f km".format(m / 1000.0)
    private fun fmtDuration(sec: Double): String {
        val total = (sec / 60.0).toInt()
        return if (total >= 60) "${total / 60}h ${total % 60}m" else "${total}m"
    }
    private fun fmtEta(sec: Double): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(System.currentTimeMillis() + (sec * 1000).toLong()))
}
