package com.example.opendash.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import com.example.opendash.dash.nav.SearchLocation
import com.example.opendash.dash.nav.SearchRanking
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.opendash.dash.nav.DestinationSearch
import com.example.opendash.data.SharedLocation
import com.example.opendash.ui.OpenDashIcons
import com.example.opendash.ui.theme.TextMid
import kotlinx.coroutines.delay

/** Only composed while the rider is editing a destination. No background polling. */
@Composable
fun DestinationAutocomplete(query: String, active: Boolean, worldwide: Boolean, onWorldwide: (Boolean) -> Unit, onChoose: (SharedLocation) -> Unit) {
    val context = LocalContext.current
    var permitted by remember { mutableStateOf(SearchLocation.permitted(context)) }
    var asked by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted || SearchLocation.permitted(context)
        requesting = false
    }
    LaunchedEffect(active, worldwide, query.trim().length >= 4) {
        if (active && !worldwide && query.trim().length >= 4 && !permitted && !asked) {
            asked = true; requesting = true
            permissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }
    // Keep the last map alive during typing; replace its pins only when results arrive.
    var results by remember(active) { mutableStateOf(emptyList<SharedLocation>()) }
    var resultQuery by remember(active) { mutableStateOf("") }
    var resultWorld by remember(active) { mutableStateOf(worldwide) }
    var origin by remember(active) { mutableStateOf<com.example.opendash.dash.nav.GeoPoint?>(null) }
    var loading by remember(query, active, worldwide, permitted, requesting) { mutableStateOf(false) }
    LaunchedEffect(query, active, worldwide, permitted, requesting) {
        if (!active || requesting || query.trim().length < 4) return@LaunchedEffect
        delay(850)
        loading = true
        try {
            val anchor = if (worldwide || !permitted) null else SearchLocation.resolve(context)
            val found = DestinationSearch.search(query, anchor, SearchLocation.country(context), worldwide)
            origin = anchor
            results = found
            resultQuery = query
            resultWorld = worldwide
        } finally {
            loading = false
        }
    }
    if (!active || query.trim().length < 4) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(if (worldwide) "Busca mundial" else if (origin != null) "Prioridade: perto de você" else "Prioridade: país (${SearchLocation.country(context)})", color = TextMid, fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton(onClick = { onWorldwide(!worldwide) }) { Text(if (worldwide) "Perto de mim" else "Qualquer lugar", fontSize = 12.sp) }
    }
    if (!worldwide && !permitted && !requesting) TextButton(onClick = {
        requesting = true; permissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }) { Text("Permitir localização aproximada") }
    if (loading || requesting) Text("Buscando sugestões…", color = TextMid, fontSize = 12.sp)
    if (!loading && !requesting && resultQuery == query && resultWorld == worldwide && results.isEmpty())
        Text("Nenhum resultado. Tente outro termo ou amplie a busca.", color = TextMid, fontSize = 12.sp)
    if (results.isNotEmpty()) {
        val pins = remember(results) { results.mapNotNull { item -> val lat = item.lat; val lng = item.lng; if (lat != null && lng != null) com.example.opendash.dash.nav.GeoPoint(lat,lng) else null } }
        OpenDashMap(riderLat = null, riderLng = null, dest = null, routePoints = emptyList(),
            hasLocationPermission = false, searchPins = pins, modifier = Modifier.fillMaxWidth().height(180.dp).padding(top = 4.dp))
        Text("Os números do mapa correspondem à lista. Escolha um local para calcular as rotas.", color = TextMid, fontSize = 12.sp)
        OpenDashCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), padding = 6.dp) {
            results.forEachIndexed { index, item ->
                if (index > 0) OpenDashDivider(Modifier.padding(horizontal = 4.dp))
                val km = SearchRanking.distance(origin,item)?.div(1000.0)
                val distance = km?.let { "≈ %.1f km em linha reta".format(it) }
                OpenDashRow("${index+1}. ${item.name}", icon = OpenDashIcons.LocationPin, sub = distance.orEmpty(), trailingIcon = true,
                    onClick = { if (resultQuery == query && resultWorld == worldwide && !loading) onChoose(item) })
            }
            Text("Photon recebe a busca e, se autorizada, sua posição aproximada. © OpenStreetMap contributors", color = TextMid, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
        }
    }
}
