package io.github.bakaakari.opticlink.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.exifinterface.media.ExifInterface
import io.github.bakaakari.lumixlink.protocol.NdFilterMath
import io.github.bakaakari.lumixlink.protocol.NdFilterMath.Exposure
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

internal data class NdRecipe(
    val meter: Double? = null, val stops: Int? = null,
    val aperture: Double? = null, val iso: Int? = null,
    val change: Boolean = false, val finalF: Double? = null, val finalIso: Int? = null,
) : java.io.Serializable {
    val seconds: Double? get() {
        if (!change) return NdFilterMath.equivalentSeconds(meter, stops)
        val from = Exposure(aperture ?: return null, iso ?: return null)
        val to = Exposure(finalF ?: from.aperture, finalIso ?: from.iso)
        return NdFilterMath.equivalentSeconds(meter, stops, from, to)
    }
    fun summary(): String = listOfNotNull(
        NdFilterMath.ND_STOPS.find { it.stops == stops }?.label,
        (if (change) finalF ?: aperture else aperture)?.let { "ƒ/$it" },
        (if (change) finalIso ?: iso else iso)?.let { "ISO $it" },
    ).joinToString("  ·  ")
}

private val apertures = listOf(1.0,1.2,1.4,1.6,1.7,1.8,2.0,2.2,2.5,2.8,3.2,3.3,3.5,3.6,4.0,4.5,5.0,5.6,6.3,6.4,7.1,8.0,9.0,10.0,11.0,13.0,14.0,16.0,18.0,20.0,22.0,25.0,29.0,32.0)
private val sensitivities = listOf(40,50,64,80,100,125,160,200,250,320,400,500,640,800,1000,1250,1600,2000,2500,3200,4000,5000,6400,8000,10000,12800,16000,20000,25600,51200)
private enum class Field { SPEED, FILTER, APERTURE, ISO, FINAL_F, FINAL_ISO }

private fun secondsLabel(t: Double): String = when {
    t < 0.5 && kotlin.math.abs(1 / t - (1 / t).roundToInt()) < 0.01 -> "1/${(1 / t).roundToInt()} s"
    t < 0.1 -> String.format(Locale.US, "%.4g s", t)
    t >= 60 -> NdFilterMath.formatExposure(t)
    else -> String.format(Locale.US, "%.2f", t).trimEnd('0').trimEnd('.') + " s"
}

@Composable
internal fun NdCalculatorPage(initial: NdRecipe, tx3: Boolean, maxSeconds: Int, onCancel: () -> Unit, onApply: (NdRecipe) -> Unit) {
    val context = LocalContext.current
    val zh = context.resources.configuration.locales[0].language == "zh"
    fun t(c: String, e: String) = if (zh) c else e
    var r by rememberSaveable { mutableStateOf(initial) }
    var field by remember { mutableStateOf<Field?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val accent = LocalBrandPalette.current.primaryBright
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            loading = true
            message = null
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        val exif = ExifInterface(it)
                        val speed = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                        require(speed.isFinite() && speed > 0)
                        val f = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it.isFinite() && it > 0 }
                        val iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it in 1..65534 }
                        NdRecipe(speed, aperture = f, iso = iso)
                    }
                }.getOrNull()
            }
            r = (read ?: NdRecipe()).copy(stops = r.stops)
            message = when {
                read == null -> t("照片缺少曝光时间，请手动选择。","No exposure time. Select it manually.")
                else -> listOfNotNull(secondsLabel(read.meter!!), read.aperture?.let { "ƒ/$it" }, read.iso?.let { "ISO $it" }).joinToString("  ·  ")
            }
            loading = false
        }
    }
    val seconds = r.seconds
    val timer = seconds?.let { NdFilterMath.timedSeconds(it, maxSeconds) }
    val filter = NdFilterMath.ND_STOPS.find { it.stops == r.stops }
    val stopUnit = t(" 档", " stops")
    val choose = t("选择", "Select")
    val speeds = NdFilterMath.BASE_SPEEDS
    val fValues = if (tx3) apertures.filter { it in 3.3..8.0 } else apertures
    val isoValues = if (tx3) sensitivities.filter { it in 80..25600 } else sensitivities
    val labels = mapOf(
        Field.SPEED to t("无镜测光快门", "Metered shutter without ND"),
        Field.FILTER to t("减光镜", "ND filter"),
        Field.APERTURE to t("测光光圈", "Metered aperture"), Field.ISO to t("测光 ISO", "Metered ISO"),
        Field.FINAL_F to t("拍摄光圈", "Final aperture"), Field.FINAL_ISO to t("拍摄 ISO", "Final ISO"),
    )
    @Composable fun Hint(value: String) = Text(value, color = OpticColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
    @Composable fun RowScope.Value(key: Field, value: String?) {
        Surface(onClick = { field = key }, enabled = !loading, modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(14.dp), color = OpticColors.SurfaceElevated) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Hint(labels.getValue(key))
                Text(value ?: choose, color = accent, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = OpticColors.Bg, contentColor = OpticColors.TextPrimary) {
            Column(Modifier.safeDrawingPadding().widthIn(max = 600.dp).padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(t("ND 换算","ND calculator"), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    TextButton(onClick = onCancel) { Text(t("取消","Cancel")) }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t("无镜测光","Meter without ND"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { picker.launch("image/*") }, enabled = !loading) {
                            Text(t("读入试拍照片","Read test photo"), color = accent)
                        }
                    }
                    Hint(t("先不装 ND。用 A 档选好光圈，关闭自动 ISO，半按快门读数。","Remove ND. In A mode choose aperture, fix ISO and half-press to meter.") +
                        if (tx3) t(" 建议 ISO 125。"," Try ISO 125.") else t(" 建议用原生低 ISO。"," Try a low native ISO."))
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    message?.let { Hint(it) }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Value(Field.SPEED, r.meter?.let(::secondsLabel))
                        Value(Field.FILTER, filter?.let { "${it.label} · ${it.stops}$stopUnit" })
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NdFilterMath.ND_STOPS.take(4).forEach { nd ->
                            val selected = r.stops == nd.stops
                            Surface(onClick = { r = r.copy(stops = nd.stops) }, modifier = Modifier.weight(1f),
                                color = if (selected) accent else OpticColors.SurfaceElevated, shape = RoundedCornerShape(12.dp)) {
                                Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    val ink = if (selected) OpticColors.Bg else OpticColors.TextPrimary
                                    Text(nd.label, color = ink, style = MaterialTheme.typography.labelMedium)
                                    Text("${nd.stops}$stopUnit", color = ink, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = OpticColors.Border)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t("调整光圈或 ISO","Change aperture or ISO"), style = MaterialTheme.typography.titleMedium)
                            if (!r.change) Hint(t("拍摄时沿用测光设置","Keep both settings unchanged"))
                        }
                        Switch(r.change, { r = r.copy(change = it) }, enabled = !loading)
                    }
                    if (r.change) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Value(Field.APERTURE, r.aperture?.let { "ƒ/$it" })
                            Value(Field.ISO, r.iso?.toString())
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Value(Field.FINAL_F, r.finalF?.let { "ƒ/$it" } ?: t("同测光","Same"))
                            Value(Field.FINAL_ISO, r.finalIso?.toString() ?: t("同测光","Same"))
                        }
                        Hint(if (tx3) t("请在机身设置拍摄光圈和 ISO。可用光圈随焦段变化。","Set both on the camera. Available apertures depend on zoom.")
                            else t("请在机身设置拍摄光圈和 ISO。","Set the final aperture and ISO on the camera."))
                    }
                    Spacer(Modifier.height(4.dp))
                }
                HorizontalDivider(color = OpticColors.Border)
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Hint(t("装镜后建议曝光","Suggested exposure with ND"))
                    Text(seconds?.let(::secondsLabel) ?: "—", style = MaterialTheme.typography.headlineLarge, color = accent)
                    Hint(when {
                        r.meter == null -> t("选择无镜快门或读入同一场景的无镜试拍照。","Select a reading or load an unfiltered test shot of this scene.")
                        filter == null -> t("选择减光镜，点卡片可选更多档位。","Choose a filter. Tap the field for more stops.")
                        seconds == null -> t("补全测光光圈和 ISO。","Enter the metered aperture and ISO.")
                        seconds < 1 -> t("请在机身直接设快门，无需 B 门计时。","Set the shutter on the camera. No Bulb timer needed.")
                        timer == null -> t("超出计时上限 ${maxSeconds} 秒。请减少 ND 档数或提高拍摄 ISO。","Over ${maxSeconds}s. Use a weaker ND or raise final ISO.")
                        else -> t("装上 ND。手机按整秒计时，不会自动改机身参数。","Fit ND. The timer uses whole seconds. Set the camera manually.")
                    })
                    Button(onClick = { onApply(r) }, enabled = timer != null && !loading,
                        modifier = Modifier.fillMaxWidth().height(52.dp), colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = OpticColors.Bg)) {
                        Text(if (timer != null) t("带入 $timer 秒计时","Use ${timer}s timer") else t("带入计时","Use timer"))
                    }
                }
            }
        }
    }
    field?.let { key ->
        val final = key == Field.FINAL_F || key == Field.FINAL_ISO
        val values = when (key) {
            Field.SPEED -> speeds.map { it.label }
            Field.FILTER -> NdFilterMath.ND_STOPS.map { "${it.label}\n${it.stops}$stopUnit" }
            Field.APERTURE, Field.FINAL_F -> fValues.map { "ƒ/$it" }
            Field.ISO, Field.FINAL_ISO -> isoValues.map { "$it" }
        }
        val current = when (key) {
            Field.SPEED -> speeds.indexOfFirst { it.seconds == r.meter }
            Field.FILTER -> NdFilterMath.ND_STOPS.indexOf(filter)
            Field.APERTURE -> fValues.indexOf(r.aperture)
            Field.FINAL_F -> fValues.indexOf(r.finalF)
            Field.ISO -> isoValues.indexOf(r.iso)
            Field.FINAL_ISO -> isoValues.indexOf(r.finalIso)
        }
        val start = if (current >= 0) current else if (key == Field.SPEED) 15 else 0
        AlertDialog(onDismissRequest = { field = null }, title = { Text(labels.getValue(key)) },
            text = {
                LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.heightIn(max = 360.dp),
                    state = rememberLazyGridState(initialFirstVisibleItemIndex = (start - 6).coerceAtLeast(0))) {
                    itemsIndexed(values) { i, label ->
                        TextButton(onClick = {
                            r = when (key) {
                                Field.SPEED -> r.copy(meter = speeds[i].seconds)
                                Field.FILTER -> r.copy(stops = NdFilterMath.ND_STOPS[i].stops)
                                Field.APERTURE -> r.copy(aperture = fValues[i])
                                Field.FINAL_F -> r.copy(finalF = fValues[i])
                                Field.ISO -> r.copy(iso = isoValues[i])
                                Field.FINAL_ISO -> r.copy(finalIso = isoValues[i])
                            }
                            if (!final && key != Field.FILTER) message = null
                            field = null
                        }, contentPadding = PaddingValues(3.dp)) {
                            Text(label, color = if (current == i) accent else OpticColors.TextPrimary)
                        }
                    }
                }
            },
            dismissButton = {
                if (final) TextButton(onClick = {
                    r = if (key == Field.FINAL_F) r.copy(finalF = null) else r.copy(finalIso = null)
                    field = null
                }) { Text(t("同测光","Same as metered")) }
            },
            confirmButton = { TextButton(onClick = { field = null }) { Text(t("取消","Cancel")) } },
            containerColor = OpticColors.Surface)
    }
}
