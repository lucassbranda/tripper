package com.example.opendash.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.opendash.BuildConfig
import com.example.opendash.ui.OpenDashIcons
import com.example.opendash.ui.components.*
import com.example.opendash.ui.theme.*
import com.example.opendash.viewmodel.ConnectionState
import com.example.opendash.viewmodel.RouteViewModel

@Composable
fun HomeScreen(
    conn: ConnectionState,
    onNavigate: (String) -> Unit,
    routeViewModel: RouteViewModel = viewModel(),
) {
    val saved by routeViewModel.saved.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var editingDestination by remember { mutableStateOf(false) }
    var worldwideSearch by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        ScreenHeader(title = "Himalayan Connect", eyebrow = "450 • v${BuildConfig.VERSION_NAME}")
        Eyebrow("Para onde vamos?")
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query, onValueChange = { query = it; editingDestination = true },
            label = { Text("Digite um endereço ou local") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        DestinationAutocomplete(query, editingDestination, worldwideSearch, { worldwideSearch = it }) { result ->
            editingDestination = false
            query = result.name
            focus.clearFocus()
            routeViewModel.chooseSearchResult(result)
            onNavigate("route")
        }
        Spacer(Modifier.height(10.dp))
        OpenDashBtn("Buscar destino", onClick = {
            editingDestination = false
            focus.clearFocus()
            routeViewModel.searchDestination(query, worldwideSearch)
            onNavigate("route")
        }, icon = OpenDashIcons.Search, enabled = query.isNotBlank(), modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(18.dp))
        OpenDashCard(modifier = Modifier.fillMaxWidth(), padding = 14.dp) {
            Text(when (conn) {
                ConnectionState.Connected -> "Painel conectado"
                ConnectionState.Searching -> "Conectando ao painel"
                ConnectionState.Offline -> "Painel desconectado"
            }, color = TextHi, fontSize = 15.sp)
            Spacer(Modifier.height(8.dp))
            OpenDashBtn(
                if (conn == ConnectionState.Connected) "Abrir mapa da moto" else "Conectar à moto / mapa livre",
                onClick = { onNavigate("dash") }, icon = OpenDashIcons.Dash, modifier = Modifier.fillMaxWidth(),
            )
            Text("O mapa acompanha sua posição mesmo sem destino.", color = TextMid, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(18.dp))
        Eyebrow("Destinos salvos")
        Spacer(Modifier.height(8.dp))
        OpenDashCard(modifier = Modifier.fillMaxWidth(), padding = 8.dp) {
            if (saved.isEmpty()) Text("Os destinos favoritos aparecerão aqui.", color = TextMid, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
            saved.forEachIndexed { i, loc ->
                if (i > 0) OpenDashDivider(Modifier.padding(horizontal = 4.dp))
                OpenDashRow(loc.name, icon = OpenDashIcons.LocationPin, sub = loc.note,
                    trailingIcon = true, onClick = { routeViewModel.selectSaved(loc); onNavigate("route") })
            }
        }
        Spacer(Modifier.height(18.dp))
        OpenDashRow("Histórico de trajetos GPS", icon = OpenDashIcons.History,
            sub = "Distância, duração e trajetos registrados", trailingIcon = true,
            onClick = { onNavigate("rides") })
    }
}
