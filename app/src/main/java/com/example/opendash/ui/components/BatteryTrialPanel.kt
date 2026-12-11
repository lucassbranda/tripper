package com.example.opendash.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.opendash.ui.theme.*
import com.example.opendash.viewmodel.DashViewModel
import com.example.opendash.dash.power.TrialProfile

@Composable
fun BatteryTrialPanel(vm: DashViewModel) {
    val state by vm.batteryTrials.collectAsState()
    fun description(p: TrialProfile) = "${p.fps} FPS • ${p.idleSeconds} s • GPS adaptativo ${if(p.adaptive) "sim" else "não"}"
    Text("Consumo médio",color=TextMid,fontSize=13.sp)
    Text(state.current?.let { "%.1f %%/h".format(it.percentPerHour) } ?: "— %/h",color=TextHi,fontSize=28.sp)
    state.profile?.let { Text(description(it),color=TextHi,fontSize=13.sp) }
    if(state.profile!=null) Text("Amostra: ${state.elapsedMinutes} min",color=TextMid,fontSize=12.sp)
    Text(state.status,color=TextMid,fontSize=12.sp)
    Text("Mede a descarga total do celular durante a transmissão, não apenas este app. Compare trajetos semelhantes, com a tela desligada e sem carregar. A leitura é aproximada (nível de bateria do Android).",color=TextMid,fontSize=12.sp)
    if(state.profile!=null) TextButton(onClick={vm.resetBatteryTrial()}) { Text("Encerrar e iniciar novo teste") }
    if(state.history.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Histórico de testes",color=TextHi,fontSize=15.sp)
        state.history.forEach { trial ->
            OpenDashDivider(Modifier.padding(vertical=4.dp))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(description(trial.profile),color=TextHi,fontSize=12.sp)
                    Text("${trial.minutes.toInt()} min • " + java.text.SimpleDateFormat("dd/MM HH:mm",java.util.Locale.getDefault()).format(java.util.Date(trial.endedAt)),color=TextMid,fontSize=11.sp)
                }
                Text("%.1f %%/h".format(trial.percentPerHour),color=TextHi,fontSize=15.sp)
            }
        }
        var confirm by remember { mutableStateOf(false) }
        TextButton(onClick={if(confirm){vm.clearBatteryHistory();confirm=false}else confirm=true}) { Text(if(confirm) "Confirmar limpeza" else "Limpar histórico") }
    }
}
