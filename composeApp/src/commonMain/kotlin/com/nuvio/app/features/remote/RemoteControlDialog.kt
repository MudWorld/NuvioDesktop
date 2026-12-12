package com.nuvio.app.features.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.wp_cancel
import nuvio.composeapp.generated.resources.wp_remote_no_devices
import nuvio.composeapp.generated.resources.wp_remote_nothing_playing
import nuvio.composeapp.generated.resources.wp_remote_open_title
import nuvio.composeapp.generated.resources.wp_remote_sent
import nuvio.composeapp.generated.resources.wp_remote_stop
import nuvio.composeapp.generated.resources.wp_remote_title
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * WatchParty point 21 (iPad / iPhone): lists the PCs of this account that are open right now,
 * offers "play this title there" and a small remote for what is playing on them.
 */
@Composable
fun RemoteControlDialog(
    media: RemoteMedia?,
    onDismiss: () -> Unit,
) {
    val devices by RemoteControlRepository.devices.collectAsStateWithLifecycle()
    val receivers = devices.values.filter { it.platform == "pc" }.sortedBy { it.name }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.wp_remote_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (receivers.isEmpty()) {
                    Text(stringResource(Res.string.wp_remote_no_devices))
                }
                receivers.forEachIndexed { index, device ->
                    if (index > 0) HorizontalDivider()
                    RemoteDeviceRow(device = device, media = media, onDismiss = onDismiss)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.wp_cancel)) }
        },
    )
}

@Composable
private fun RemoteDeviceRow(device: RemoteDevice, media: RemoteMedia?, onDismiss: () -> Unit) {
    fun send(action: String, value: Long = 0L, withMedia: RemoteMedia? = null) {
        RemoteControlRepository.send(RemoteCommand(to = device.deviceId, action = action, value = value, media = withMedia))
    }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(device.name.ifBlank { "PC" }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        val playing = device.playing
        Text(
            text = playing?.title?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.wp_remote_nothing_playing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (playing != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = { send(RemoteCommand.SEEK_BY, -10_000L) }) { Icon(Icons.Default.FastRewind, contentDescription = "-10 s") }
                IconButton(onClick = { send(RemoteCommand.PLAY_PAUSE) }) {
                    Icon(if (playing.paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = null)
                }
                IconButton(onClick = { send(RemoteCommand.SEEK_BY, 10_000L) }) { Icon(Icons.Default.FastForward, contentDescription = "+10 s") }
                IconButton(onClick = { send(RemoteCommand.STOP) }) {
                    Icon(Icons.Default.Stop, contentDescription = stringResource(Res.string.wp_remote_stop))
                }
            }
        }
        if (media != null) {
            FilledTonalButton(
                onClick = {
                    send(RemoteCommand.OPEN, withMedia = media)
                    val name = device.name.ifBlank { "PC" }
                    CoroutineScope(Dispatchers.Main).launch {
                        NuvioToastController.show(getString(Res.string.wp_remote_sent, name))
                    }
                    onDismiss()
                },
                modifier = Modifier.padding(top = 2.dp),
            ) { Text(stringResource(Res.string.wp_remote_open_title)) }
        }
    }
}
