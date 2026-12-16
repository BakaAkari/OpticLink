package io.github.bakaakari.opticlink.design.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bakaakari.opticlink.design.shader.DeviceTilt
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticMotion
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

enum class FocalZoomCommand {
    WIDE_FAST,
    WIDE_NORMAL,
    TELE_NORMAL,
    TELE_FAST,
    STOP,
}

@Composable
fun FocalDialWheel(
    focalMm: Int,
    onDragZoom: (FocalZoomCommand) -> Unit,
    onStopZoom: () -> Unit,
    onEstimateFocal: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    val stops = remember { intArrayOf(24, 28, 35, 50, 85, 135, 200, 360) }
    val clamped = focalMm.coerceIn(24, 360)
    val targetFrac = (ln(clamped / 24.0) / ln(15.0)).toFloat().coerceIn(0f, 1f)
    val smoothFrac by animateFloatAsState(
        targetValue = targetFrac,
        animationSpec = OpticMotion.spatialFast(),
        label = "focalNeedle",
    )
    var lastDetent by remember { mutableIntStateOf(24) }
    var activeDragZoom by remember { mutableStateOf<FocalZoomCommand?>(null) }

    val shape = RoundedCornerShape(14.dp)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = String.format(Locale.US, "%dmm", clamped),
                color = OpticColors.Amber,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = String.format(Locale.US, "%.1f×", clamped / 24.0),
                color = OpticColors.TextSecondary,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(shape)
                .background(OpticColors.Surface)
                .border(1.dp, OpticColors.Border, shape)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            activeDragZoom = null
                            onStopZoom()
                        },
                        onDragCancel = {
                            activeDragZoom = null
                            onStopZoom()
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val speed = abs(dragAmount)
                            val desired = when {
                                dragAmount > 1.5f && speed > 14f -> FocalZoomCommand.TELE_FAST
                                dragAmount > 1.5f -> FocalZoomCommand.TELE_NORMAL
                                dragAmount < -1.5f && speed > 14f -> FocalZoomCommand.WIDE_FAST
                                dragAmount < -1.5f -> FocalZoomCommand.WIDE_NORMAL
                                else -> null
                            }
                            if (desired != null && desired != activeDragZoom) {
                                activeDragZoom = desired
                                onDragZoom(desired)
                            }
                            val curF = (ln(clamped / 24.0) / ln(15.0)).toFloat()
                            val nextF = (curF + dragAmount / (size.width.coerceAtLeast(1) * 1.15f)).coerceIn(0f, 1f)
                            val estMm = (24.0 * 15.0.pow(nextF.toDouble())).toInt().coerceIn(24, 360)
                            onEstimateFocal(estMm)
                            val nearest = stops.minByOrNull { abs(it - estMm) } ?: 24
                            if (nearest != lastDetent && abs(nearest - estMm) <= 3) {
                                lastDetent = nearest
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                        },
                    )
                },
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val padX = 14.dp.toPx()
                val trackW = (size.width - padX * 2).coerceAtLeast(1f)
                val baseline = size.height * 0.62f

                drawLine(
                    color = OpticColors.BorderBright,
                    start = Offset(padX, baseline),
                    end = Offset(padX + trackW, baseline),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )

                val needleX = padX + trackW * smoothFrac
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(OpticColors.Amber.copy(alpha = 0.55f), OpticColors.Amber),
                        startX = padX,
                        endX = needleX.coerceAtLeast(padX + 1f),
                    ),
                    start = Offset(padX, baseline),
                    end = Offset(needleX, baseline),
                    strokeWidth = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )

                val fineCount = 36
                for (i in 0..fineCount) {
                    val f = i / fineCount.toFloat()
                    val x = padX + trackW * f
                    drawLine(
                        color = OpticColors.TextMuted.copy(alpha = 0.45f),
                        start = Offset(x, baseline - 4.dp.toPx()),
                        end = Offset(x, baseline),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                for (mm in stops) {
                    val f = (ln(mm / 24.0) / ln(15.0)).toFloat()
                    val x = padX + trackW * f
                    val near = abs(mm - clamped) <= 4
                    drawLine(
                        color = if (near) OpticColors.Amber else OpticColors.TextSecondary.copy(alpha = 0.7f),
                        start = Offset(x, baseline - 10.dp.toPx()),
                        end = Offset(x, baseline + 2.dp.toPx()),
                        strokeWidth = if (near) 1.8.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                drawCircle(
                    color = palette.primary.copy(alpha = 0.30f),
                    radius = 9.dp.toPx(),
                    center = Offset(needleX, baseline),
                )
                drawCircle(
                    color = palette.primaryBright,
                    radius = 4.5.dp.toPx(),
                    center = Offset(needleX, baseline),
                )
            }
        }
    }
}

/**
 * Brand-adaptive machined titanium hardware shutter dial.
 * Adapts anodized accent ring (Fujifilm Vermilion vs Lumix Crimson) automatically via [LocalBrandPalette].
 */
@Composable
fun MachinedShutterDial(
    centerLabel: String,
    subLabel: String,
    progress: Float,
    activeRun: Boolean,
    exposing: Boolean,
    enabled: Boolean,
    tilt: DeviceTilt,
    onPressDown: () -> Unit,
    onPressUp: (cancelled: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    diameter: Dp = 224.dp,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val latestDown by rememberUpdatedState(onPressDown)
    val latestUp by rememberUpdatedState(onPressUp)

    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = OpticMotion.spatialBouncy(),
        label = "dialScale",
    )
    val smoothProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = OpticMotion.effectsFast(),
        label = "dialProgress",
    )
    val coreTextColor by animateColorAsState(
        targetValue = if (exposing) Color.White else Color(0xFF0B0D11),
        animationSpec = OpticMotion.effectsFast(),
        label = "dialTextColor",
    )

    Box(
        modifier = modifier
            .size(diameter)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.58f
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    // A tilt/countdown recomposition must not cancel the matching release.
                    val release = latestUp
                    var cancelled = true
                    pressed = true
                    try {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        latestDown()
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            if (!change.pressed) {
                                cancelled = false
                                change.consume()
                                break
                            }
                        }
                    } finally {
                        pressed = false
                        release(cancelled)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = minOf(size.width, size.height) / 2f - 4.dp.toPx()

            val sx = tilt.x * r * 0.6f
            val sy = tilt.y * r * 0.6f

            if (exposing || activeRun) {
                val glowColor = if (exposing) palette.shutterRing else OpticColors.Emerald
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor.copy(alpha = 0.34f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r * 1.08f,
                    ),
                    radius = r * 1.08f,
                    center = Offset(cx, cy),
                )
            }

            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF454D5E), Color(0xFF232833), Color(0xFF14171E)),
                    start = Offset(cx - r + sx, cy - r + sy),
                    end = Offset(cx + r + sx, cy + r + sy),
                ),
                radius = r,
                center = Offset(cx, cy),
            )

            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(Color.White.copy(alpha = 0.38f), Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                    start = Offset(cx - r + sx, cy - r + sy),
                    end = Offset(cx + r, cy + r),
                ),
                radius = r - 0.8.dp.toPx(),
                center = Offset(cx, cy),
                style = Stroke(width = 1.2.dp.toPx()),
            )

            drawCircle(
                color = Color(0xFF0A0C10),
                radius = r * 0.80f,
                center = Offset(cx, cy),
            )

            val ringRadius = r * 0.70f
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(palette.shutterRingBright, palette.shutterRing, palette.shutterRingDeep),
                    start = Offset(cx - ringRadius + sx, cy - ringRadius + sy),
                    end = Offset(cx + ringRadius + sx, cy + ringRadius + sy),
                ),
                radius = ringRadius,
                center = Offset(cx, cy),
                style = Stroke(width = r * 0.115f),
            )

            if (activeRun && smoothProgress > 0f) {
                val pr = r * 0.91f
                val arcColor = if (exposing) OpticColors.Amber else OpticColors.Emerald
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = 360f * smoothProgress,
                    useCenter = false,
                    topLeft = Offset(cx - pr, cy - pr),
                    size = Size(pr * 2f, pr * 2f),
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round),
                )
            }

            val coreR = r * (if (pressed) 0.555f else 0.585f)
            if (exposing) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.shutterRingBright, palette.shutterRing, palette.shutterRingDeep),
                        center = Offset(cx + sx * 0.3f, cy + sy * 0.3f),
                        radius = coreR * 1.2f,
                    ),
                    radius = coreR,
                    center = Offset(cx, cy),
                )
            } else {
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFFF3F6FB), Color(0xFFC8CFD9), Color(0xFF969FAD)),
                        start = Offset(cx - coreR + sx, cy - coreR + sy),
                        end = Offset(cx + coreR, cy + coreR),
                    ),
                    radius = coreR,
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.42f),
                    radius = coreR * 0.78f,
                    center = Offset(cx, cy),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (centerLabel.isNotEmpty()) {
                Text(
                    text = centerLabel,
                    color = coreTextColor,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                )
            }
            if (subLabel.isNotEmpty()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    text = subLabel,
                    color = if (exposing) Color.White.copy(alpha = 0.8f) else Color(0xFF475162),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                )
            }
        }
    }
}
