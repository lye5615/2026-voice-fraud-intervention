package com.example.callguard.presentation.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.callguard.domain.interfaces.RiskLevel
import com.example.callguard.domain.interfaces.RiskScore
import com.example.callguard.domain.interfaces.SttStatus
import com.example.callguard.domain.service.CallService
import com.example.callguard.domain.model.MessageSource
import com.example.callguard.presentation.viewmodel.CallViewModel

private val Bg = Color(0xFF0F0E17)
private val CardBg = Color(0xFF1E1B29)
private val Cyan = Color(0xFF00F2FE)
private val Purple = Color(0xFF4FACFE)
private val Red = Color(0xFFFF3B30)
private val Amber = Color(0xFFFFCC00)
private val Green = Color(0xFF34C759)
private val Light = Color(0xFFE2E1E6)
private val Muted = Color(0xFF9F9BA8)

@Composable
fun CallGuardApp(viewModel: CallViewModel) {
    val state by viewModel.callState.collectAsState()
    val warning by viewModel.warningState.collectAsState()
    Surface(Modifier.fillMaxSize(), color = Bg) {
        Box(Modifier.fillMaxSize()) {
            when (state) {
                CallService.CallState.IDLE, CallService.CallState.ERROR -> DialScreen(viewModel)
                CallService.CallState.RINGING -> ConnectingScreen(viewModel)
                CallService.CallState.CONNECTED -> ActiveCallScreen(viewModel)
                CallService.CallState.DISCONNECTED -> ConnectingScreen(viewModel)
            }
            if (warning.visible) WarningDialog(viewModel, warning.detectedCount)
        }
    }
}

@Composable
private fun DialScreen(viewModel: CallViewModel) {
    val context = LocalContext.current
    val state by viewModel.callState.collectAsState()
    val status by viewModel.connectionStatus.collectAsState()
    val stt by viewModel.sttStatus.collectAsState()
    var server by rememberSaveable { mutableStateOf("192.168.0.10") }
    var room by rememberSaveable { mutableStateOf("demo-room") }

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(20.dp))
        Text("CallGuard", color = Cyan, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
        Text("보이스피싱 탐지 WebRTC 통화", color = Muted)
        StatusCard(status, stt, state == CallService.CallState.ERROR)
        OutlinedTextField(
            value = server, onValueChange = { server = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Signaling server IP 또는 ws:// URL") },
            supportingText = { Text("예: 192.168.0.10 → ws://192.168.0.10:8080") },
            singleLine = true, colors = fieldColors()
        )
        OutlinedTextField(
            value = room, onValueChange = { room = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Room ID") }, singleLine = true, colors = fieldColors()
        )
        Button(
            onClick = { viewModel.startLanCall(context, server, room) },
            enabled = server.isNotBlank() && room.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Color.Black)
        ) { Icon(Icons.Default.Wifi, null); Spacer(Modifier.width(8.dp)); Text("LAN 통화 시작", fontWeight = FontWeight.Bold) }
        OutlinedButton(
            onClick = { viewModel.startLoopbackCall(context) }, modifier = Modifier.fillMaxWidth().height(50.dp)
        ) { Icon(Icons.Default.Loop, null); Spacer(Modifier.width(8.dp)); Text("이 기기에서 Loopback 테스트") }
        Text("첫 참가자가 방을 만들고, 두 번째 참가자가 같은 Room ID로 입장합니다.", color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ConnectingScreen(viewModel: CallViewModel) {
    val status by viewModel.connectionStatus.collectAsState()
    val stt by viewModel.sttStatus.collectAsState()
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(color = Cyan)
        Spacer(Modifier.height(24.dp))
        Text(status, color = Light, textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(sttLabel(stt), color = sttColor(stt), fontSize = 12.sp)
        Spacer(Modifier.height(36.dp))
        Button(onClick = viewModel::endCall, colors = ButtonDefaults.buttonColors(containerColor = Red)) {
            Icon(Icons.Default.CallEnd, null); Spacer(Modifier.width(8.dp)); Text("취소")
        }
    }
}

@Composable
private fun ActiveCallScreen(viewModel: CallViewModel) {
    val status by viewModel.connectionStatus.collectAsState()
    val stt by viewModel.sttStatus.collectAsState()
    val risk by viewModel.riskScore.collectAsState()
    val transcripts by viewModel.transcripts.collectAsState()
    val localMuted by viewModel.isLocalMuted.collectAsState()
    val remoteMuted by viewModel.isRemoteMuted.collectAsState()
    var testText by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StatusCard(status, stt, false)
        RiskCard(risk)
        Card(colors = CardDefaults.cardColors(containerColor = CardBg), modifier = Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.padding(12.dp)) {
                Text("실시간 녹취", color = Cyan, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(transcripts, key = { it.id }) { item ->
                        val label = when (item.source) {
                            MessageSource.LOCAL -> "나"
                            MessageSource.REMOTE -> "상대방"
                            MessageSource.SYSTEM -> "시스템"
                        }
                        val prefix = if (item.isTestMessage) "[테스트] " else ""
                        Text(
                            "$label: $prefix${item.text}",
                            color = when {
                                item.source == MessageSource.SYSTEM -> Amber
                                item.isFinal -> Light
                                else -> Muted
                            },
                            fontSize = 13.sp,
                            fontWeight = if (item.source == MessageSource.SYSTEM) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = testText, onValueChange = { testText = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("TTS 탐지 테스트 문장") },
            supportingText = { Text("내 발화로 전송되며 상대 기기에서 위험을 탐지합니다.") },
            colors = fieldColors()
        )
        Button(
            onClick = { viewModel.sendTestSpeech(testText); testText = "" },
            enabled = testText.isNotBlank(), modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Purple, contentColor = Color.Black)
        ) { Icon(Icons.Default.RecordVoiceOver, null); Spacer(Modifier.width(6.dp)); Text("TTS 재생 + 탐지 입력") }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RoundControl(if (localMuted) Icons.Default.MicOff else Icons.Default.Mic, localMuted, viewModel::toggleLocalMute)
            FloatingActionButton(onClick = viewModel::endCall, containerColor = Red) { Icon(Icons.Default.CallEnd, "통화 종료") }
            RoundControl(if (remoteMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, remoteMuted, viewModel::toggleRemoteMute)
        }
    }
}

@Composable
private fun StatusCard(status: String, stt: SttStatus, error: Boolean) {
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("연결: $status", color = if (error) Red else Light, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(sttLabel(stt), color = sttColor(stt), fontSize = 12.sp)
            if (stt == SttStatus.MODEL_MISSING) Text("scripts/setup-vosk-model.sh 실행 후 앱을 다시 빌드하세요.", color = Amber, fontSize = 11.sp)
        }
    }
}

@Composable
private fun RiskCard(risk: RiskScore) {
    val color = when (risk.level) { RiskLevel.SAFE -> Green; RiskLevel.SUSPICIOUS -> Amber; RiskLevel.SCAM -> Red }
    Card(colors = CardDefaults.cardColors(containerColor = CardBg), modifier = Modifier.fillMaxWidth().border(1.dp, color, RoundedCornerShape(12.dp))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("고유 의심 키워드", color = Muted, fontSize = 12.sp)
                Text("${risk.uniqueCount} / ${risk.warningThreshold}", color = color, fontWeight = FontWeight.Bold)
            }
            Text(
                if (risk.uniqueCount >= risk.warningThreshold) "경고 이후 새 고유 키워드 1개에서 재경고" else "${risk.warningThreshold - risk.uniqueCount}개 더 검출되면 경고",
                color = color, fontSize = 11.sp
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(risk.matchedKeywords) { keyword ->
                    Surface(color = color.copy(alpha = .18f), shape = RoundedCornerShape(8.dp)) {
                        Text(keyword, color = color, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun WarningDialog(viewModel: CallViewModel, count: Int) {
    AlertDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Default.Warning, null, tint = Red) },
        title = { Text("보이스피싱 위험 경고", color = Red, fontWeight = FontWeight.Bold) },
        text = { Text("고유 의심 키워드 ${count}개가 누적되었습니다. 통화를 종료하거나 위험을 인지하고 계속 진행하세요.") },
        confirmButton = {
            Button(onClick = viewModel::endCall, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text("통화 강제 끊기") }
        },
        dismissButton = { OutlinedButton(onClick = viewModel::dismissOverlay) { Text("경고 무시 및 통화 계속") } },
        containerColor = CardBg, textContentColor = Light
    )
}

@Composable
private fun RoundControl(icon: androidx.compose.ui.graphics.vector.ImageVector, active: Boolean, action: () -> Unit) {
    IconButton(onClick = action, modifier = Modifier.size(52.dp).background(if (active) Amber.copy(alpha = .25f) else CardBg, CircleShape)) {
        Icon(icon, null, tint = if (active) Amber else Light)
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Light, unfocusedTextColor = Light,
    focusedBorderColor = Cyan, unfocusedBorderColor = Muted,
    focusedLabelColor = Cyan, unfocusedLabelColor = Muted,
    cursorColor = Cyan
)

private fun sttLabel(status: SttStatus) = when (status) {
    SttStatus.LOADING -> "STT 모델: 로딩 중"
    SttStatus.READY -> "STT 모델: 준비됨 (일반 + 키워드 문법)"
    SttStatus.MODEL_MISSING -> "STT 모델: 설치되지 않음"
    SttStatus.ERROR -> "STT 모델: 로드 오류"
}

private fun sttColor(status: SttStatus) = when (status) {
    SttStatus.READY -> Green
    SttStatus.LOADING -> Amber
    else -> Red
}
