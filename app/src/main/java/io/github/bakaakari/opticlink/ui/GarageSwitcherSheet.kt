package io.github.bakaakari.opticlink.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.bakaakari.lumixlink.LumixHub
import io.github.bakaakari.opticlink.OpticCoordinator
import io.github.bakaakari.opticlink.api.CameraBrand
import io.github.bakaakari.opticlink.design.components.OpticIcons
import io.github.bakaakari.opticlink.design.theme.OpticColors
import pl.mwgo.ffsync.NearbyDiscovery
import pl.mwgo.ffsync.ui.SettingsController

internal data class BodyChoice(
    val brand: CameraBrand,
    val key: String,
    val name: String,
    val serial: String? = null,
    val nearbyFuji: NearbyDiscovery.DiscoveredDevice? = null,
    val newDevice: Boolean = false,
) {
    val id get() = (if (brand == CameraBrand.LUMIX) "lumix:" else "fuji:") + key
}

@Composable
internal fun GarageSwitcherSheet(
    current: String, controller: SettingsController, tick: Int, initialScan: Boolean,
    withBluetooth: (() -> Unit) -> Unit, dismiss: () -> Unit, select: (BodyChoice) -> Unit,
    manual: () -> Unit, qr: () -> Unit, settings: () -> Unit, disconnect: () -> Unit, power: () -> Unit,
) {
    val ctx = LocalContext.current
    val zh = ctx.resources.configuration.locales[0].language == "zh"
    fun t(c: String, e: String) = if (zh) c else e
    val state = controller.state
    val nearby by LumixHub.ble.nearby.collectAsState()
    val scanning by LumixHub.ble.scanningNearby.collectAsState()
    val profiles by LumixHub.cameras.collectAsState()
    var searching by remember { mutableStateOf(initialScan) }
    var page by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<BodyChoice?>(null) }
    var change by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<BodyChoice?>(null) }
    val all = remember(tick, profiles, state.pairedDevices, current, change) {
        OpticCoordinator.allPairedDevices().map { d ->
            BodyChoice(d.brand, d.addressOrSsid, d.displayName, profiles.find { it.id == d.addressOrSsid }?.serial)
        }.sortedByDescending { it.id == current }
    }
    val saved = all.filter { it.id == current || !OpticCoordinator.hidden(it.id) }
    val found = buildList {
        addAll(all.filterNot { it in saved })
        NearbyDiscovery.visible(state.nearbyDevices, false).filter { it.isCamera }.forEach {
            add(BodyChoice(CameraBrand.FUJIFILM, it.address, it.name ?: "FUJIFILM", nearbyFuji = it, newDevice = true))
        }
        nearby.forEach { add(BodyChoice(CameraBrand.LUMIX, it.id, it.name, it.serial, newDevice = true)) }
    }.filter { hit -> saved.none { it.id == hit.id } }
    val running = scanning || state.scanningNearby
    fun stop() {
        if (controller.state.scanningNearby) controller.toggleNearbyScan()
        LumixHub.ble.stopNearbyScan()
    }
    fun scan() {
        searching = true
        page = 0
        withBluetooth {
            if (!controller.state.scanningNearby) controller.toggleNearbyScan()
            LumixHub.ble.startNearbyScan()
        }
    }
    LaunchedEffect(Unit) {
        if (searching && LumixHub.ble.isBluetoothReady()) scan()
    }
    DisposableEffect(Unit) { onDispose { stop() } }
    var removing by remember { mutableStateOf(false) }
    val edit = editing
    if (edit != null && removing) {
        AlertDialog(onDismissRequest = { removing = false }, title = { Text(t("从列表移除？","Remove from list?")) },
            text = { Text(t("保留配对与照片，可在添加相机中恢复。","Pairing and photos are kept. Restore via Add camera.")) },
            confirmButton = { TextButton(onClick = {
                if (edit.id != current) OpticCoordinator.hide(edit.id, true)
                removing = false; editing = null; change++
            }) { Text(t("移除","Remove")) } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(t("取消","Cancel")) } })
        return
    }
    if (edit != null) {
        var name by remember(edit.id) { mutableStateOf(OpticCoordinator.label(edit.id, edit.name)) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(edit.name) },
            text = { Column { OutlinedTextField(name, { name = it.take(24) }, singleLine = true, label = { Text(t("本机昵称","Nickname")) })
                if (edit.id != current) TextButton(onClick = { removing = true }) { Text(t("从列表移除","Remove from list")) }
            } },
            confirmButton = { TextButton(onClick = { OpticCoordinator.rename(edit.id, name); change++; editing = null }) { Text(t("保存","Save")) } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(t("取消","Cancel")) } })
        return
    }
    val pending = pairing
    if (pending != null) {
        AlertDialog(onDismissRequest = { pairing = null }, title = { Text(pending.name) },
            text = { Text(if (pending.brand == CameraBrand.FUJIFILM)
                t("在相机上打开配对注册，核对设备后确认系统配对请求。","Enable pairing registration on the camera, then confirm the system prompt.")
                else t("请确认机身身份。首次注册可能需要临时连接相机 Wi-Fi，完成后热点会关闭。","Check the camera identity. Registration may briefly join the camera Wi-Fi.")) },
            confirmButton = { TextButton(onClick = { select(pending) }) { Text(t("开始配对","Pair")) } },
            dismissButton = { TextButton(onClick = { pairing = null }) { Text(t("返回","Back")) } })
        return
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.Center) {
            val compact = maxHeight < 530.dp
            val count = if (compact) 1 else 3
            val order = remember(searching) { linkedMapOf<String,Int>() }
            val devices = if (searching) found.sortedBy { order.getOrPut(it.id) { order.size } } else saved
            val last = (devices.size - 1).coerceAtLeast(0) / count
            val index = page.coerceIn(0,last)
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().background(OpticColors.Surface, RoundedCornerShape(26.dp))
                .padding(horizontal = 20.dp, vertical = if (compact) 6.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 1.dp else 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (more) t("连接与设置","Connection") else if (searching) t("附近相机","Nearby cameras") else t("我的相机","My cameras"),
                        Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { if (more) more = false else if (searching && saved.isNotEmpty()) { stop(); searching = false; page = 0 } else dismiss() }) { Text(t("返回","Back")) }
                }
                if (more) {
                    listOf(t("扫描松下二维码","Scan LUMIX QR") to qr, t("手动连接松下 Wi-Fi","Manual LUMIX Wi-Fi") to manual,
                        t("传输与系统设置","Preferences") to settings, t("断开当前连接","Disconnect") to disconnect).forEach { (name,action) ->
                        TextButton(onClick = action, modifier = Modifier.fillMaxWidth()) { Text(name) }
                    }
                    if (current.startsWith("lumix:") && LumixHub.session.value != null)
                        TextButton(onClick = power, modifier = Modifier.fillMaxWidth()) { Text(t("关闭相机","Power off camera"), color = OpticColors.CrimsonBright) }
                } else {
                    if (searching && running) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (devices.isEmpty()) {
                        val allowed = LumixHub.ble.hasPermissions()
                        val enabled = LumixHub.ble.isBluetoothReady()
                        Text(when {
                            !searching -> t("还没有添加相机","No cameras yet")
                            !allowed -> t("允许访问附近设备后即可查找相机。","Allow Nearby devices to find cameras.")
                            !enabled -> t("请开启手机蓝牙。","Turn on Bluetooth.")
                            running -> t("正在查找富士和松下相机…","Looking for FUJIFILM and LUMIX…")
                            else -> t("未发现新相机。请打开机身配对模式。","No new cameras. Enable pairing on the camera.")
                        }, color = OpticColors.TextSecondary)
                        if (searching && !enabled) TextButton(onClick = {
                            val intent = if (allowed) Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))
                            ctx.startActivity(intent)
                        }) { Text(t("系统设置","System settings")) }
                    }
                    devices.drop(index * count).take(count).forEach { d ->
                        val selected = d.id == current
                        val accent = if (d.brand == CameraBrand.LUMIX) OpticColors.CrimsonBright else OpticColors.EmeraldBright
                        Row(Modifier.fillMaxWidth().background(if (selected) OpticColors.SurfaceElevated else OpticColors.Surface, RoundedCornerShape(14.dp))
                            .clickable { when {
                                d.newDevice -> { stop(); pairing = d }
                                OpticCoordinator.hidden(d.id) -> { OpticCoordinator.hide(d.id, false); change++; stop(); searching = false; page = 0 }
                                else -> select(d)
                            } }
                            .padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(OpticIcons.Camera, null, tint = accent)
                            Column(Modifier.weight(1f)) {
                                Text(OpticCoordinator.label(d.id, d.name), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                Text(d.brand.shortCode + "  ·  " + (d.serial ?: d.key).takeLast(4) +
                                    if (selected) t("  ·  当前","  ·  Current") else "", color = OpticColors.TextSecondary, fontSize = 12.sp)
                            }
                            if (d.newDevice) Text(t("配对","Pair"), color = accent)
                            else if (OpticCoordinator.hidden(d.id)) Text(t("恢复","Restore"), color = accent)
                            else TextButton(onClick = { editing = d }) { Text(t("管理","Manage")) }
                        }
                    }
                    if (last > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = index > 0, onClick = { page = index - 1 }) { Text("‹") }
                        Text("${index+1} / ${last+1}")
                        TextButton(enabled = index < last, onClick = { page = index + 1 }) { Text("›") }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        FilledTonalButton(onClick = { if (searching && running) stop() else scan() }) {
                            Text(if (!searching) t("＋ 添加相机","Add camera") else if (running) t("停止","Stop") else t("重新查找","Search"))
                        }
                        TextButton(onClick = { stop(); more = true }) { Text(t("更多方式","More")) }
                    }
                }
            }
        }
    }
}
