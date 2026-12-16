package io.github.bakaakari.opticlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.opticlink.R
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.components.TactileSurface
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors

@Composable
internal fun ManualLumixWifiDialog(
    onDismiss: () -> Unit,
    onScanQr: () -> Unit,
    onConnect: (ssid: String, password: String, host: String) -> Unit,
) {
    val activeCam = LumixHub.activeCamera
    val initialSsid = activeCam?.ssid ?: LumixHub.prefs.lastSsid.orEmpty()
    val initialPass = activeCam?.let { LumixHub.prefs.getCameraPassword(it.id) }
        ?: LumixHub.prefs.lastPassword.orEmpty()
    val initialHost = activeCam?.host ?: LumixHub.prefs.lastHost

    var ssid by remember { mutableStateOf(initialSsid) }
    var password by remember { mutableStateOf(initialPass) }
    var host by remember { mutableStateOf(initialHost) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OpticColors.SurfaceElevated,
        title = {
            Text(stringResource(R.string.optic_action_manual_wifi), color = OpticColors.TextPrimary)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TactileSurface(
                    onClick = onScanQr,
                    cornerRadius = 14.dp,
                    backgroundColor = OpticColors.Crimson.copy(alpha = 0.22f),
                    borderColor = OpticColors.CrimsonBright.copy(alpha = 0.65f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = OpticIcons.QrCode,
                            contentDescription = null,
                            tint = OpticColors.CrimsonBright,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.optic_qr_scan_camera),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = OpticColors.CrimsonBright,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.optic_lumix_manual_guide_wifi),
                    style = MaterialTheme.typography.labelSmall,
                    color = OpticColors.TextSecondary,
                )
                Text(
                    text = stringResource(R.string.optic_lumix_manual_guide_ble),
                    style = MaterialTheme.typography.labelSmall,
                    color = OpticColors.TextMuted,
                )
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it },
                    label = { Text("SSID (留空=当前系统 Wi-Fi)") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = password,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    onValueChange = { password = it },
                    label = { Text("Password") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host IP") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConnect(ssid.trim(), password, host.trim().ifBlank { "192.168.54.1" }) }) {
                Text(stringResource(R.string.optic_action_confirm), color = LocalBrandPalette.current.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.optic_action_cancel), color = OpticColors.TextSecondary)
            }
        },
    )
}
