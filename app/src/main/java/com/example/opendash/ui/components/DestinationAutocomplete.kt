package com.example.opendash.ui.components

import androidx.compose.foundation.layout.*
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
fun DestinationAutocomplete(query: String, active: Boolean, onChoose: (SharedLocation) -> Unit) {
    // Keep the last map alive during typing; replace its pins only when results arrive.
    var results by remember(active) { mutableStateOf(emptyList<SharedLocation>()) }
    var resultQuery by remember(active) { mutableStateOf("") }
    var loading by remember(query, active) { mutableStateOf(false) }
    LaunchedEffect(query, active) {
        if (!active || query.trim().length < 4) return@LaunchedEffect
        delay(850)
        loading = true
        try {
            results = DestinationSearch.search(query)
            resultQuery = query
        } finally {
            loading = false
        }
    }
    if (!active || query.trim().length < 4) return
    if (loading) Text("Buscando sugestões…", color = TextMid, fontSize = 12.sp)
    if (results.isNotEmpty()) {
        val pins = remember(results) { results.mapNotNull { item -> val lat = item.lat; val lng = item.lng; if (lat != null && lng != null) com.example.opendash.dash.nav.GeoPoint(lat,lng) else null } }
        OpenDashMap(riderLat = null, riderLng = null, dest = null, routePoints = emptyList(),
            hasLocationPermission = false, searchPins = pins, modifier = Modifier.fillMaxWidth().height(180.dp).padding(top = 4.dp))
        Text("Os números do mapa correspondem à lista. Escolha um local para calcular as rotas.", color = TextMid, fontSize = 12.sp)
        OpenDashCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), padding = 6.dp) {
            results.forEachIndexed { index, item ->
                if (index > 0) OpenDashDivider(Modifier.padding(horizontal = 4.dp))
                OpenDashRow("${index+1}. ${item.name}", icon = OpenDashIcons.LocationPin, trailingIcon = true,
                    onClick = { if (resultQuery == query) onChoose(item) })
            }
            Text("Sugestões: Photon / © OpenStreetMap contributors", color = TextMid, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
        }
    }
}
