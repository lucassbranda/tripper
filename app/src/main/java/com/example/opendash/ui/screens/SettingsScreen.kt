package com.example.opendash.ui.screens

import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import com.example.opendash.dash.map.RadarAlertStyle
import com.example.opendash.dash.map.RadarAlertLayout
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.example.opendash.BuildConfig
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.opendash.ui.OpenDashIcons
import com.example.opendash.ui.components.*
import com.example.opendash.ui.theme.*
import com.example.opendash.data.DashWallpaperFit
import com.example.opendash.data.DashWallpaperKind
import com.example.opendash.data.DashWallpaperPaths
import com.example.opendash.viewmodel.AuthViewModel
import com.example.opendash.viewmodel.ConnectionState
import com.example.opendash.viewmodel.DashViewModel

private enum class MorePage(val title: String) {
    ROOT("More"),
    SETTINGS("Settings"),
    ABOUT("About"),
    HELP("Help"),
    TERMS("Terms & Conditions"),
    LICENSE("License"),
    CHANGELOG("Changelog"),
}

@Composable
fun SettingsScreen(
    conn: ConnectionState,
    onConnChange: (ConnectionState) -> Unit,
    authViewModel: AuthViewModel,
    dashViewModel: DashViewModel,
    onSignedOut: () -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val dash by dashViewModel.ui.collectAsState()
    val voiceManager = remember { com.example.opendash.dash.nav.VoiceManager.get(ctx) }
    val voiceMode by voiceManager.mode.collectAsState()
    val voice = when (voiceMode) {
        com.example.opendash.dash.nav.VoiceMode.OFF -> "Off"
        com.example.opendash.dash.nav.VoiceMode.CHIME -> "Chime"
        com.example.opendash.dash.nav.VoiceMode.FULL -> "Full TTS"
    }
    var confirmForget by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)) {
        ScreenHeader(title = "Ajustes", eyebrow = "Himalayan Connect")
        SectionLabel("Conexão com a moto")
        SettingsGroup(padding = 14.dp) {
            Text(if (conn == ConnectionState.Connected) "Painel conectado" else "Painel não conectado", color = TextHi)
            if (dash.ssid.isNotBlank()) Text(dash.ssid, color = TextMid, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            if (conn == ConnectionState.Connected) {
                OpenDashBtn("Desconectar", onClick = { dashViewModel.disconnect() }, modifier = Modifier.fillMaxWidth())
            }
            OpenDashBtn("Esquecer pareamento", onClick = { confirmForget = true }, variant = BtnVariant.Ghost, modifier = Modifier.fillMaxWidth())
        }
        SectionLabel("Compatibilidade com o painel")
        SettingsGroup(padding = 14.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Mapa reduzido (experimental)", color = TextHi, fontSize = 15.sp)
                    Text("Imagem central com faixa superior livre de mapa. O vídeo continua ativo. Não garante exibição do RPM nativo.", color = TextMid, fontSize = 12.sp)
                }
                Switch(checked = dash.reducedMap, onCheckedChange = { dashViewModel.setReducedMap(it) })
            }
            Text("Último modo informado: ${dash.nativeDisplayMode}", color = TextMid, fontSize = 12.sp)
        }
        SectionLabel("Busca e mapas gratuitos")
        SettingsGroup(padding = 14.dp) {
            Text("Busca: Photon. Rotas: OSRM. Mapas: OpenStreetMap / OpenFreeMap.", color = TextHi, fontSize = 13.sp)
            Text("© OpenStreetMap contributors — openstreetmap.org/copyright. As buscas enviam o texto digitado ao Photon; rotas enviam origem e destino ao OSRM. Serviços públicos sem garantia de disponibilidade.", color = TextMid, fontSize = 12.sp)
        }
        SectionLabel("Mapa")
        SettingsGroup(padding = 14.dp) {
            Text(if (dash.headingUp) "Orientação: sentido da viagem" else "Orientação: norte para cima", color = TextHi)
            OpenDashBtn("Alterar orientação", onClick = { dashViewModel.toggleHeadingUp() }, variant = BtnVariant.Secondary, modifier = Modifier.fillMaxWidth())
            Text("Mapa contínuo, inclusive sem rota. A transmissão funciona com a tela do celular desligada.", color = TextMid, fontSize = 13.sp)
            var zoomDraft by remember(dash.initialZoom) { mutableStateOf(dash.initialZoom.toFloat()) }
            Text("Zoom inicial: ${zoomDraft.toInt()}", color=TextHi, fontSize=15.sp)
            Slider(value=zoomDraft, onValueChange={zoomDraft=it},
                onValueChangeFinished={dashViewModel.setInitialZoom(zoomDraft.toInt())},
                valueRange=11f..20f,steps=8)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("Mais área",color=TextMid,fontSize=12.sp)
                Text("Mais detalhes",color=TextMid,fontSize=12.sp)
            }
            Text("Zoom atual: ${dash.mapZoom}. O ajuste inicial é salvo e aplicado ao mapa. O joystick continua funcionando manualmente.",color=TextMid,fontSize=12.sp)
            Text("Mapas em cache ajudam em falhas temporárias de internet. Não há download de regiões nem cálculo de rotas offline.",color=TextMid,fontSize=12.sp)
        }
        SectionLabel("Tema do mapa no painel")
        SettingsGroup(padding = 14.dp) {
            val themes = listOf(
                com.example.opendash.dash.map.MapTheme.LIGHT to "Claro",
                com.example.opendash.dash.map.MapTheme.DARK to "Escuro",
                com.example.opendash.dash.map.MapTheme.AUTO to "Automático (Android)",
            )
            themes.forEach { (theme, label) ->
                Row(Modifier.fillMaxWidth().clickable { dashViewModel.setMapTheme(theme) },
                    verticalAlignment=Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected=dash.mapTheme==theme,
                        onClick={dashViewModel.setMapTheme(theme)})
                    Text(label,color=TextHi,fontSize=15.sp)
                }
            }
            Text("Escuro: fundo escuro, nomes de ruas claros e rota azul. Alteração imediata, sem reconectar ou baixar novamente os mapas.",color=TextMid,fontSize=12.sp)
            Text("Automático segue o tema do Android. O protocolo da moto ainda não oferece um sinal de tema claro/escuro validado; selecione manualmente para combinar com o painel.",color=TextMid,fontSize=12.sp)
        }
        SectionLabel("Radares")
        SettingsGroup(padding = 14.dp) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Exibir radares no painel",color=TextHi,fontSize=15.sp)
                    Text("Marcadores e aviso visual aproximado de proximidade.",color=TextMid,fontSize=12.sp)
                }
                Switch(checked=dash.radarsEnabled,onCheckedChange={dashViewModel.setRadarsEnabled(it)})
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Atualizar automaticamente",color=TextHi,fontSize=15.sp)
                    Text("OSM a cada 24h; CTTU Recife a cada 7 dias (durante uso conectado).",color=TextMid,fontSize=12.sp)
                }
                Switch(checked=dash.radarAuto,onCheckedChange={dashViewModel.setRadarAuto(it)})
            }
            val savedStyle=dash.radarAlertStyle
            var alertStyle by remember(savedStyle) { mutableStateOf(savedStyle) }
            Spacer(Modifier.height(8.dp))
            Text("Personalizar aviso de radar",color=TextHi,fontSize=16.sp,fontWeight=FontWeight.Bold)
            Text("Somente o aviso de aproximação. Não altera os marcadores sobre as ruas.",color=TextMid,fontSize=12.sp)
            Canvas(Modifier.fillMaxWidth().height(166.dp)) {
                val c=drawContext.canvas.nativeCanvas
                val scale=minOf(size.width/526f,size.height/300f)
                val p=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                c.save()
                c.translate((size.width-526f*scale)/2,(size.height-300f*scale)/2)
                c.scale(scale,scale)
                p.color=android.graphics.Color.rgb(23,29,38)
                c.drawCircle(263f,150f,148f,p)
                p.color=android.graphics.Color.rgb(66,79,94)
                p.style=android.graphics.Paint.Style.STROKE;p.strokeWidth=2f
                c.drawCircle(263f,150f,141f,p)
                p.style=android.graphics.Paint.Style.FILL
                val msg="Radar próximo · 300 m · 60 km/h"
                p.textSize=13f;p.isFakeBoldText=true;p.textAlign=android.graphics.Paint.Align.CENTER
                val bounds=RadarAlertLayout.bounds(526f,300f,p.measureText(msg)+24f,25f,alertStyle)
                p.color=android.graphics.Color.rgb(42,45,53)
                c.drawRoundRect(bounds.cx-bounds.halfW,bounds.cy-bounds.halfH,bounds.cx+bounds.halfW,bounds.cy+bounds.halfH,8f*bounds.scale,8f*bounds.scale,p)
                p.color=android.graphics.Color.rgb(255,210,115);p.textSize=13f*bounds.scale
                val fm=p.fontMetrics
                c.drawText(msg,bounds.cx,bounds.cy-(fm.ascent+fm.descent)/2,p)
                c.restore()
            }
            Text("Tamanho: ${alertStyle.sizePercent}%",color=TextHi,fontSize=14.sp)
            Slider(value=alertStyle.sizePercent.toFloat(),onValueChange={alertStyle=alertStyle.copy(sizePercent=it.toInt())},
                onValueChangeFinished={dashViewModel.setRadarAlertStyle(alertStyle)},valueRange=60f..160f,steps=9)
            Text("Posição horizontal: ${alertStyle.horizontal}%",color=TextHi,fontSize=14.sp)
            Slider(value=alertStyle.horizontal.toFloat(),onValueChange={alertStyle=alertStyle.copy(horizontal=it.toInt())},
                onValueChangeFinished={dashViewModel.setRadarAlertStyle(alertStyle)},valueRange=0f..100f,steps=19)
            Text("Posição vertical: ${alertStyle.vertical}%",color=TextHi,fontSize=14.sp)
            Slider(value=alertStyle.vertical.toFloat(),onValueChange={alertStyle=alertStyle.copy(vertical=it.toInt())},
                onValueChangeFinished={dashViewModel.setRadarAlertStyle(alertStyle)},valueRange=0f..100f,steps=19)
            Text("Os limites são ajustados ao formato circular do painel, para evitar cortar o texto.",color=TextMid,fontSize=12.sp)
            OpenDashBtn("Restaurar posição e tamanho",onClick={dashViewModel.setRadarAlertStyle(RadarAlertStyle())},variant=BtnVariant.Secondary,modifier=Modifier.fillMaxWidth())
            val status=dash.radarStatus
            fun date(value:Long):String = if(value<=0L) "Ainda não baixada" else
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(value))
            Text("OpenStreetMap: ${date(status.lastUpdated)}",color=TextMid,fontSize=12.sp)
            Text("CTTU Recife: ${date(status.cttuUpdated)}",color=TextMid,fontSize=12.sp)
            Text("${status.count} registros em cache da área e rota • ${status.notice}",color=TextHi,fontSize=12.sp)
            if(!status.busy) OpenDashBtn("Atualizar agora",onClick={dashViewModel.refreshRadars()},variant=BtnVariant.Secondary,modifier=Modifier.fillMaxWidth())
            Text("Raio de consulta de 50 km em torno de uma célula aproximada; antecipa a área da rota. Pontos baixados funcionam offline. Dados de radares fixos © OpenStreetMap contributors e CTTU Recife (ODbL). A cobertura e a velocidade cadastrada podem estar incompletas. Respeite sempre a sinalização.",color=TextMid,fontSize=12.sp)
        }
        SectionLabel("Diagnóstico de vídeo")
        SettingsGroup(padding=14.dp) {
            Text("Teste com a moto parada e sem rota. O modo de teste usa o limite de FPS selecionado sem redução por inatividade; a proteção térmica continua ativa. Volte ao modo normal antes de sair.",color=TextMid,fontSize=12.sp)
            val testOptions=listOf(0 to "Normal",1 to "Teste A — mapa real",2 to "Teste B — animação sem mapa",
                3 to "Teste C — mapa em movimento contínuo",4 to "Teste D — mapa com GPS simulado")
            for((mode,name) in testOptions) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected=dash.videoTestMode==mode,
                        enabled=mode==0 || (dash.stage==com.example.opendash.viewmodel.ConnStage.STREAMING && !dash.hasRoute && dash.destLatLng==null),onClick={dashViewModel.setVideoTestMode(mode)})
                    Text(name,color=TextHi,fontSize=14.sp)
                }
            }
            Text("C e D • Mesmo percurso de 30 s em Recife, a 54 km/h, com curva entre 10 e 20 s. D usa posições simuladas a cada segundo e interpolação. Mantenha o mesmo zoom. O teste volta ao modo normal sozinho.",color=TextMid,fontSize=12.sp)
            if(dash.videoTestMode!=0) Text("Teste em andamento • ${dash.trialSeconds} / 30 s",color=Gold,fontSize=14.sp)
            else if(dash.trialReports.isNotEmpty()) Text("${dash.trialNotice} • ${dash.trialReports.size} relatórios em memória",color=TextHi,fontSize=13.sp)
            if(dash.trialReports.isNotEmpty()) {
                Text(dash.trialReports.first(),color=TextMid,fontSize=12.sp)
                OpenDashBtn("Copiar testes concluídos",onClick={
                    val cb=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cb.setPrimaryClip(android.content.ClipData.newPlainText("Testes V0.23",dash.trialReports.reversed().joinToString("\n")))
                    android.widget.Toast.makeText(ctx,"Relatórios copiados",android.widget.Toast.LENGTH_SHORT).show()
                },variant=BtnVariant.Secondary,modifier=Modifier.fillMaxWidth())
            }
            val d=dash.videoDiagnostics
            val ackLabel=if(dash.decodedFps>0f) "%.1f FPS".format(dash.decodedFps) else "sem confirmação"
            fun intervals(v:com.example.opendash.dash.video.IntervalSummary):String =
                if(v.count==0) "Sem amostras" else "%.0f / %d ms".format(v.mean,v.worst)
            Text("Intervalo médio / maior nos últimos ~2 segundos",color=TextMid,fontSize=12.sp)
            Text("Renderização: ${intervals(d.rendered)}",color=TextHi,fontSize=13.sp)
            Text("Codificação: ${intervals(d.encoded)}",color=TextHi,fontSize=13.sp)
            Text("Envio RTP: ${intervals(d.sent)}",color=TextHi,fontSize=13.sp)
            Text("Confirmação painel: ${intervals(d.confirmed)}",color=TextHi,fontSize=13.sp)
            Text("Alvo: ${dash.targetFps} • codificado: %.1f • enviado: %.1f • ACK: $ackLabel".format(dash.effectiveFps,d.sentFps),color=TextHi,fontSize=12.sp)
            Text("Pior desenho: ${d.worstRenderMs} ms • envio: ${d.worstSendMs} ms • fila: ${d.worstQueueMs} ms",color=TextMid,fontSize=12.sp)
            Text("Último IDR: ${d.lastIdrBytes/1024} KiB • descartes: ${d.dropped} • ressincronizações: ${d.resyncs}",color=TextMid,fontSize=12.sp)
            Text("Sem ACK, a taxa exibida pelo painel é desconhecida. Ausência de ACK não reduz o perfil. O resumo guarda os últimos 6 testes até fechar o app.",color=TextMid,fontSize=11.sp)
            OpenDashBtn("Copiar últimos 2 segundos",onClick={
                val report=buildString {
                    appendLine("Himalayan V0.23 • teste: ${testOptions.firstOrNull { it.first==dash.videoTestMode }?.second} • alvo ${dash.targetFps} FPS • térmico ${dash.thermal}")
                    appendLine("Render: ${intervals(d.rendered)} | Encode: ${intervals(d.encoded)} | RTP: ${intervals(d.sent)} | ACK: ${intervals(d.confirmed)}")
                    appendLine("Codificado: ${dash.effectiveFps}; enviado: ${d.sentFps}; ACK: $ackLabel")
                    appendLine("Pior desenho ${d.worstRenderMs} ms; envio ${d.worstSendMs} ms; fila ${d.worstQueueMs} ms; IDR ${d.lastIdrBytes} bytes; descartes ${d.dropped}; resyncs ${d.resyncs}")
                }
                val clip=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clip.setPrimaryClip(android.content.ClipData.newPlainText("Diagnóstico de vídeo",report))
                android.widget.Toast.makeText(ctx,"Diagnóstico copiado",android.widget.Toast.LENGTH_SHORT).show()
            },variant=BtnVariant.Secondary,modifier=Modifier.fillMaxWidth())
        }
        SectionLabel("Fluidez do mapa (FPS)")
        SettingsGroup(padding = 14.dp) {
            Text("Teste com a moto parada. Selecione a fluidez, desconecte e reconecte para aplicar. 8 FPS preserva o perfil da V0.16.", color = TextMid, fontSize = 13.sp)
            val options = listOf(
                4 to "Compatibilidade",
                5 to "Referência oficial",
                8 to "Estável (V0.16)",
                12 to "Suave",
                15 to "Equilibrado",
                20 to "Alta fluidez",
                30 to "Máximo experimental",
            )
            options.forEach { (fps, name) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { dashViewModel.setMaxFps(fps) }.padding(vertical = 8.dp),
                ) {
                    androidx.compose.material3.RadioButton(selected = dash.requestedFps == fps,
                        onClick = { dashViewModel.setMaxFps(fps) })
                    Column(Modifier.weight(1f)) {
                        Text("$name • até $fps FPS", color = TextHi, fontSize = 15.sp)
                        Text("Intervalo alvo: ${1000 / fps} ms/quadro" + if (fps > 8) " • experimental" else "", color = TextMid, fontSize = 11.sp)
                    }
                }
            }
            var idleDraft by remember(dash.idleSeconds) { mutableStateOf(dash.idleSeconds.toFloat()) }
            Text("Tempo parado antes de reduzir a 2 FPS: ${idleDraft.toInt()} s", color = TextHi, fontSize = 15.sp)
            Slider(value=idleDraft, onValueChange={ idleDraft=it },
                onValueChangeFinished={ dashViewModel.setIdleSeconds(idleDraft.toInt()) },
                valueRange=0f..120f, steps=119)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("0 s",color=TextMid,fontSize=12.sp)
                Text("120 s",color=TextMid,fontSize=12.sp)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(4,10,30,60).forEach { sec ->
                    androidx.compose.material3.TextButton(onClick={idleDraft=sec.toFloat(); dashViewModel.setIdleSeconds(sec)}) { Text("${sec}s") }
                }
            }
            Text("O ajuste vale imediatamente. Ao detectar movimento, o FPS volta ao limite ativo. Com aquecimento: limite automático de 8 ou 4 FPS.", color = TextMid, fontSize = 12.sp)
            if (dash.activeFps > 0) {
                Text("Limite ativo: ${dash.activeFps} FPS • alvo atual: ${dash.targetFps} FPS", color = TextHi, fontSize = 13.sp)
                Text("Codificado: %.1f FPS".format(dash.effectiveFps) + if(dash.decodedFps>0f) " • ACK: %.1f FPS".format(dash.decodedFps) else " • Sem confirmação do painel", color = TextMid, fontSize = 12.sp)
                if (dash.activeFps != dash.requestedFps) Text("Desconecte e reconecte com a moto parada para aplicar a seleção.", color = Gold, fontSize = 12.sp)
            }
            dash.fpsNotice?.let { Text(it, color = Warn, fontSize = 12.sp) }
            Text("Se houver instabilidade, volte a 8 FPS e reconecte. 20/30 FPS podem elevar consumo e ultrapassar a capacidade do painel.", color = TextMid, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Suavização adaptativa do GPS", color = TextHi, fontSize = 15.sp)
                    Text("Experimental e independente do FPS. Ajusta a interpolação ao intervalo das posições; não altera o GPS real nem a rota.", color = TextMid, fontSize = 12.sp)
                }
                Switch(checked = dash.adaptiveMotion, onCheckedChange = { dashViewModel.setAdaptiveMotion(it) })
            }
            Text("Desativada: mantém a interpolação original da V0.16. Compare com ela antes de ativar.", color = TextMid, fontSize = 12.sp)
        }
        SectionLabel("Consumo de bateria")
        var showBattery by remember { mutableStateOf(false) }
        SettingsGroup(padding = 14.dp) {
            OpenDashBtn(if(showBattery) "Ocultar medição" else "Abrir medição de consumo", onClick={showBattery=!showBattery}, variant=BtnVariant.Secondary, modifier=Modifier.fillMaxWidth())
            if(showBattery) BatteryTrialPanel(dashViewModel)
        }
        SectionLabel("Instruções de voz")
        SettingsGroup(padding = 14.dp) {
            OpenDashSegmented(listOf("Off", "Chime", "Full TTS"), voice, {
                voiceManager.setMode(when (it) {
                    "Off" -> com.example.opendash.dash.nav.VoiceMode.OFF
                    "Full TTS" -> com.example.opendash.dash.nav.VoiceMode.FULL
                    else -> com.example.opendash.dash.nav.VoiceMode.CHIME
                })
            }, Modifier.fillMaxWidth())
        }
        SectionLabel("Sobre")
        Text("Himalayan Connect ${BuildConfig.VERSION_NAME} — derivado do OpenDash (Apache 2.0). Protocolo Tripper não oficial. Configure com a moto parada. Dados de navegação são locais; endereços e rotas usam serviços externos.", color = TextMid, fontSize = 13.sp)
        Text("Código: github.com/lucassbranda/tripper", color = TextMid, fontSize = 12.sp)
    }
    if (confirmForget) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Esquecer a moto?") },
            text = { Text("Será necessário parear novamente.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    dashViewModel.disconnect(); dashViewModel.forgetDash(); confirmForget = false
                }) { Text("Esquecer") }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmForget = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun SettingsGroup(
    modifier: Modifier = Modifier,
    padding: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 0.dp,
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
private fun SettingsIconBubble(icon: ImageVector, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(46.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(21.dp))
    }
}

@Composable
private fun SettingsDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
}

@Composable
private fun SettingsToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = on,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            checkedBorderColor = MaterialTheme.colorScheme.primary,
            uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            uncheckedBorderColor = MaterialTheme.colorScheme.outline,
        ),
    )
}

@Composable
private fun MoreRow(
    icon: ImageVector,
    title: String,
    sub: String,
    last: Boolean = false,
    control: @Composable () -> Unit = {
        Icon(OpenDashIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    },
    onClick: (() -> Unit)? = null,
) {
    SettingRow(icon = icon, title = title, sub = sub, control = control, last = last, onClick = onClick)
}

@Composable
private fun MoreInformationPage(page: MorePage, onBack: () -> Unit) {
    val sections = when (page) {
        MorePage.ABOUT -> listOf(
            "OpenDash v${BuildConfig.VERSION_NAME}" to "Open-source navigation, ride management, dash wallpapers, media cards, and call controls for compatible Tripper displays.",
            "Privacy" to "OpenDash works locally by default. Dash credentials use encrypted preferences and wallpaper media stays in app-private storage.",
        )
        MorePage.HELP -> listOf(
            "Connect to Tripper Dash" to "Turn on the bike, choose Connect to dash, select the RE_* network, and confirm the exact SSID before it is saved.",
            "Navigation" to "Share a destination from Google Maps, review the route, start navigation, and connect the dash. Active navigation keeps its existing projection behavior.",
            "Dash wallpaper" to "Add up to five images, GIFs, or MP4 videos. Video playback is capped at 8 fps. Crop with the display guide, then use joystick left/right while the dash is idle.",
            "Media and calls" to "Grant notification access for now-playing and caller cards. Grant call-control permission separately to answer with UP and reject or end with DOWN.",
        )
        MorePage.TERMS -> listOf(
            "Independent project" to "OpenDash is independent and community-built. The Tripper protocol is unofficial and reverse-engineered.",
            "Ride responsibly" to "Configure the app before riding. Do not interact with the phone in motion, and always follow local laws and road conditions.",
            "No warranty" to "The software is provided without warranty. Compatibility can vary by Android device, vehicle firmware, and connected applications.",
        )
        MorePage.LICENSE -> listOf(
            "OpenDash" to "Distributed under the license included with the source repository.",
            "Open-source components" to "OpenDash uses Kotlin, Jetpack Compose, MapLibre, OpenFreeMap, OSRM, AndroidX, and other libraries under their respective licenses.",
            "Source" to "github.com/subtlesayak/open-dash",
        )
        MorePage.CHANGELOG -> listOf(
            "1.3 stable" to listOf(
                "Material 3 Expressive UI refresh across the app.",
                "Added Dynamic Wallpaper theming as the first theme option.",
                "Added Auto Day/Night black-and-white theme as the second theme option.",
                "Kept motorcycle theme palettes available after the dynamic and auto modes.",
                "Improved app-wide theme contrast so Garage, dialogs, cards, buttons, and spare-part rows stay readable across light, dynamic, and motorcycle themes.",
                "Active vehicle selection with vehicle-specific garage and expense data.",
                "New expenses now default to the current selected vehicle without an editable vehicle field.",
                "Redesigned Garage with editable odometer and average mileage from the latest five fill-ups.",
                "Spare-part details, interval editing, history, and service logging.",
                "Fuel entries no longer delete when tapped.",
                "Monthly and all-time expense filtering and sharing.",
                "Dash wallpaper video decoding capped at 8 FPS.",
                "Improved navigation transitions and general UI fixes.",
            ).joinToString("\n") { "- $it" },
        )
        else -> emptyList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .padding(18.dp)
            .padding(bottom = 24.dp),
    ) {
        ScreenHeader(title = page.title, onBack = onBack)
        sections.forEach { (title, body) ->
            SettingsGroup(modifier = Modifier.padding(bottom = 12.dp), padding = 16.dp) {
                Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = GeistFamily)
                Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun SectionLabel(label: String) {
    Text(
        label,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = GeistFamily,
        modifier = Modifier.padding(top = 22.dp, bottom = 9.dp, start = 2.dp),
    )
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    sub: String? = null,
    control: @Composable () -> Unit,
    last: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 12.dp, vertical = 13.dp),
    ) {
        SettingsIconBubble(icon, modifier = Modifier.size(42.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = GeistFamily)
            if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        control()
    }
}

private fun wallpaperPreviewFromUri(
    context: android.content.Context,
    uri: Uri,
): androidx.compose.ui.graphics.ImageBitmap? {
    val mime = context.contentResolver.getType(uri).orEmpty()
    return if (mime.startsWith("video/")) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?.asImageBitmap()
            } finally {
                retriever.release()
            }
        }.getOrNull()
    } else {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                val src = ImageDecoder.createSource(context.contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }.asImageBitmap()
            }.getOrNull()
        } else {
            context.contentResolver.openInputStream(uri).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }
    }
}

private fun wallpaperPreviewFromVideo(path: String): androidx.compose.ui.graphics.ImageBitmap? =
    runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?.asImageBitmap()
        } finally {
            retriever.release()
        }
    }.getOrNull()

@Composable
private fun DashCropPreview(
    image: androidx.compose.ui.graphics.ImageBitmap,
    horizontalBias: Float,
    verticalBias: Float,
    fit: DashWallpaperFit,
    modifier: Modifier = Modifier,
    showGuide: Boolean = true,
) {
    Canvas(
        modifier = modifier
            .aspectRatio(526f / 300f)
            .clip(RoundedCornerShape(20.dp))
            .background(Bg0),
    ) {
        if (fit == DashWallpaperFit.CROP) {
            val srcRatio = image.width.toFloat() / image.height.toFloat()
            val dstRatio = size.width / size.height
            val (srcOffset, srcSize) = if (srcRatio > dstRatio) {
                val cropW = (image.height * dstRatio).toInt().coerceAtLeast(1)
                val extra = (image.width - cropW).coerceAtLeast(0)
                val left = ((extra / 2f) + (extra / 2f) * horizontalBias.coerceIn(-1f, 1f)).toInt()
                IntOffset(left, 0) to IntSize(cropW, image.height)
            } else {
                val cropH = (image.width / dstRatio).toInt().coerceAtLeast(1)
                val extra = (image.height - cropH).coerceAtLeast(0)
                val top = ((extra / 2f) + (extra / 2f) * verticalBias.coerceIn(-1f, 1f)).toInt()
                IntOffset(0, top) to IntSize(image.width, cropH)
            }
            drawImage(
                image = image,
                srcOffset = srcOffset,
                srcSize = srcSize,
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt(), size.height.toInt()),
            )
        } else {
            val scale = if (fit == DashWallpaperFit.FIT_HEIGHT) {
                size.height / image.height.toFloat()
            } else {
                size.width / image.width.toFloat()
            }
            val drawW = (image.width * scale).toInt().coerceAtLeast(1)
            val drawH = (image.height * scale).toInt().coerceAtLeast(1)
            val left = ((size.width.toInt() - drawW) / 2)
            val top = ((size.height.toInt() - drawH) / 2)
            drawImage(
                image = image,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(image.width, image.height),
                dstOffset = IntOffset(left, top),
                dstSize = IntSize(drawW, drawH),
            )
        }
        if (showGuide) {
            drawDashVisibilityGuide()
        }
    }
}

private fun DashWallpaperFit.label(): String = when (this) {
    DashWallpaperFit.CROP -> "Crop"
    DashWallpaperFit.FIT_HEIGHT -> "Fit height"
    DashWallpaperFit.FIT_WIDTH -> "Fit width"
}

private fun String.toWallpaperFit(): DashWallpaperFit = when (this) {
    "Fit height" -> DashWallpaperFit.FIT_HEIGHT
    "Fit width" -> DashWallpaperFit.FIT_WIDTH
    else -> DashWallpaperFit.CROP
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDashVisibilityGuide() {
    val visibleRect = androidx.compose.ui.geometry.Rect(
        left = size.width * 0.02f,
        top = 0f,
        right = size.width * 0.98f,
        bottom = size.height * 1.78f,
    )
    drawArc(
        color = Gold.copy(alpha = 0.95f),
        startAngle = 180f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(visibleRect.left, visibleRect.top),
        size = Size(visibleRect.width, visibleRect.height),
        style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawLine(
        color = Gold.copy(alpha = 0.7f),
        start = Offset(size.width * 0.02f, size.height - 1f),
        end = Offset(size.width * 0.98f, size.height - 1f),
        strokeWidth = 2.dp.toPx(),
    )
}
