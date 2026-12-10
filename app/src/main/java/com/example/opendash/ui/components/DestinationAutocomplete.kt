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
    var results by remember(query, active) { mutableStateOf(emptyList<SharedLocation>()) }
    var loading by remember(query, active) { mutableStateOf(false) }
    LaunchedEffect(query, active) {
        if (!active || query.trim().length < 4) return@LaunchedEffect
        delay(850)
        loading = true
        try {
            results = DestinationSearch.search(query)
        } finally {
            loading = false
        }
    }
    if (!active || query.trim().length < 4) return
    if (loading) Text("Buscando sugestões…", color = TextMid, fontSize = 12.sp)
    if (results.isNotEmpty()) {
        OpenDashCard(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), padding = 6.dp) {
            results.forEachIndexed { index, item ->
                if (index > 0) OpenDashDivider(Modifier.padding(horizontal = 4.dp))
                OpenDashRow(item.name, icon = OpenDashIcons.LocationPin, trailingIcon = true,
                    onClick = { onChoose(item) })
            }
            Text("Sugestões: Photon / © OpenStreetMap contributors", color = TextMid, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
        }
    }
}
