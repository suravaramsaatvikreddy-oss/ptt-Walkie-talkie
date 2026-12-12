package com.example.pttwalkie

import android.app.Application
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class PttViewModel(app: Application) : AndroidViewModel(app) {
    val ptt = NearbyPtt(app)
    override fun onCleared() {
        ptt.shutdown()
    }
}

class MainActivity : ComponentActivity() {
    private val vm: PttViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            PttTheme { PttScreen(vm.ptt) }
        }
    }

    override fun onStop() {
        // Never keep the mic open in the background.
        vm.ptt.stopTransmit()
        super.onStop()
    }
}

// ------------------------------------------------------------------ Theme

private val Ink = Color(0xFF14181C)
private val Panel = Color(0xFF1E252B)
private val Ring = Color(0xFF3A4650)
private val Amber = Color(0xFFFFB000)
private val Teal = Color(0xFF3DDBC0)
private val Alarm = Color(0xFFE5574D)
private val TextMain = Color(0xFFE8EDF0)
private val TextMuted = Color(0xFF8C99A3)

@Composable
fun PttTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Amber,
            onPrimary = Ink,
            background = Ink,
            surface = Panel,
            onSurface = TextMain,
            onBackground = TextMain,
            outline = Ring
        ),
        content = content
    )
}

// ------------------------------------------------------------------ Screen

@Composable
fun PttScreen(ptt: NearbyPtt) {
    val context = LocalContext.current

    val status by ptt.status.collectAsStateWithLifecycle()
    val role by ptt.role.collectAsStateWithLifecycle()
    val detail by ptt.detail.collectAsStateWithLifecycle()
    val remoteName by ptt.remoteName.collectAsStateWithLifecycle()
    val endpoints by ptt.endpoints.collectAsStateWithLifecycle()
    val transmitting by ptt.transmitting.collectAsStateWithLifecycle()
    val receiving by ptt.receiving.collectAsStateWithLifecycle()

    var nickname by rememberSaveable { mutableStateOf(Build.MODEL ?: "Phone") }
    var permissionsDenied by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (context.hasAllPermissions()) {
            permissionsDenied = false
            pendingAction?.invoke()
        } else {
            permissionsDenied = true
        }
        pendingAction = null
    }

    fun withPermissions(action: () -> Unit) {
        if (context.hasAllPermissions()) {
            permissionsDenied = false
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(requiredPermissions())
        }
    }

    val idle = status == ConnStatus.Disconnected
    val connected = status == ConnStatus.Connected

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Ink)
            .safeDrawingPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            "PTT Walkie",
            color = TextMain,
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold
        )

        StatusPanel(status = status, detail = detail, remoteName = remoteName)

        if (permissionsDenied) {
            Text(
                "Permissions are required to find nearby phones and use the microphone. " +
                    "Tap Host or Scan to ask again, or enable them in system Settings. " +
                    "On Android 12 and older, also turn on Location.",
                color = Alarm,
                fontSize = 14.sp
            )
        }

        OutlinedTextField(
            value = nickname,
            onValueChange = { nickname = it.take(24) },
            label = { Text("Device nickname") },
            singleLine = true,
            enabled = idle && role == Role.None,
            modifier = Modifier.fillMaxWidth()
        )

        if (connected || status == ConnStatus.Connecting) {
            OutlinedButton(
                onClick = { ptt.disconnect() },
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text("Disconnect") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RoleButton(
                    label = "Host / Advertise",
                    selected = role == Role.Host,
                    modifier = Modifier.weight(1f)
                ) { withPermissions { ptt.startHosting(nickname) } }
                RoleButton(
                    label = "Scan / Discover",
                    selected = role == Role.Scanner,
                    modifier = Modifier.weight(1f)
                ) { withPermissions { ptt.startScanning(nickname) } }
            }
            if (role != Role.None) {
                OutlinedButton(
                    onClick = { ptt.disconnect() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Stop") }
            }
        }

        // Middle area: nearby hosts while scanning
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (role == Role.Scanner && idle) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (endpoints.isEmpty()) {
                        Text(
                            "No hosts in range yet. On the other phone, tap Host / Advertise.",
                            color = TextMuted,
                            fontSize = 15.sp
                        )
                    } else {
                        Text("Hosts nearby", color = TextMuted, fontSize = 14.sp)
                        endpoints.forEach { ep ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Panel)
                                    .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    ep.name,
                                    color = TextMain,
                                    fontSize = 17.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(onClick = { ptt.connectTo(ep) }) { Text("Connect") }
                            }
                        }
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            PttButton(
                enabled = connected,
                transmitting = transmitting,
                receiving = receiving,
                onDown = { ptt.startTransmit() },
                onUp = { ptt.stopTransmit() }
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun RoleButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier.height(48.dp)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier.height(48.dp)) {
            Text(label, color = TextMain)
        }
    }
}

@Composable
private fun StatusPanel(status: ConnStatus, detail: String, remoteName: String?) {
    val color = when (status) {
        ConnStatus.Disconnected -> Alarm
        ConnStatus.Connecting -> Amber
        ConnStatus.Connected -> Teal
    }
    val label = when (status) {
        ConnStatus.Disconnected -> "Disconnected"
        ConnStatus.Connecting -> "Connecting"
        ConnStatus.Connected -> "Connected" + (remoteName?.let { " to $it" } ?: "")
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Panel)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(10.dp))
            Text(label, color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Text(detail, color = TextMuted, fontSize = 14.sp)
    }
}

@Composable
private fun PttButton(
    enabled: Boolean,
    transmitting: Boolean,
    receiving: Boolean,
    onDown: () -> Unit,
    onUp: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val currentDown by rememberUpdatedState(onDown)
    val currentUp by rememberUpdatedState(onUp)

    val ringTarget = when {
        !enabled -> Ring
        transmitting -> Amber
        receiving -> Teal
        else -> Color(0xFF6B7B88)
    }
    val fillTarget = when {
        !enabled -> Panel
        transmitting -> Amber
        receiving -> Color(0xFF173A36)
        else -> Panel
    }
    val ring by animateColorAsState(ringTarget, label = "ring")
    val fill by animateColorAsState(fillTarget, label = "fill")

    val label = when {
        !enabled -> "Not connected"
        transmitting -> "Talking"
        receiving -> "Receiving"
        else -> "Hold to talk"
    }
    val labelColor = if (transmitting) Ink else if (enabled) TextMain else TextMuted

    Box(
        modifier = Modifier
            .size(240.dp)
            .clip(CircleShape)
            .background(fill)
            .border(8.dp, ring, CircleShape)
            .pointerInput(enabled) {
                detectTapGestures(
                    onPress = {
                        if (enabled) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentDown()
                            try {
                                tryAwaitRelease()
                            } finally {
                                currentUp()
                            }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = labelColor,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
    }
}
