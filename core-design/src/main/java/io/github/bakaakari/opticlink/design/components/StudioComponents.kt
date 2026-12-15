package io.github.bakaakari.opticlink.design.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.bakaakari.opticlink.design.shader.DeviceTilt
import io.github.bakaakari.opticlink.design.shader.metallicRimBorder
import io.github.bakaakari.opticlink.design.theme.LocalBrandPalette
import io.github.bakaakari.opticlink.design.theme.OpticColors
import io.github.bakaakari.opticlink.design.theme.OpticMotion

/** Driver-agnostic RGB + Luminance histogram data passed to [StudioHistogram]. */
class HistogramData(
    val red: IntArray,
    val green: IntArray,
    val blue: IntArray,
    val luma: IntArray,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TactileSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    cornerRadius: Dp = 18.dp,
    pressedScale: Float = 0.955f,
    haptic: Int = HapticFeedbackConstants.KEYBOARD_TAP,
    backgroundColor: Color = OpticColors.Surface,
    borderColor: Color = OpticColors.Border,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = OpticMotion.spatialFast(),
        label = "tactileScale",
    )
    val shape = RoundedCornerShape(cornerRadius)

    val clickMod = if (onLongClick != null) {
        Modifier.combinedClickable(
            enabled = enabled,
            interactionSource = interaction,
            indication = null,
            onClick = {
                view.performHapticFeedback(haptic)
                onClick()
            },
            onLongClick = {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongClick()
            },
        )
    } else {
        Modifier.clickable(
            enabled = enabled,
            interactionSource = interaction,
            indication = null,
            onClick = {
                view.performHapticFeedback(haptic)
                onClick()
            },
        )
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.45f
            }
            .clip(shape)
            .background(backgroundColor, shape)
            .border(1.dp, borderColor, shape)
            .then(clickMod),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/** Brand-adaptive primary anodized hardware action button with spring press and specular rim. */
@Composable
fun OpticActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 56.dp,
    cornerRadius: Dp = 18.dp,
    tilt: DeviceTilt = DeviceTilt(),
    time: Float = 0f,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.96f else 1f,
        animationSpec = OpticMotion.spatialFast(),
        label = "actionScale",
    )
    val shape = RoundedCornerShape(cornerRadius)
    val gradient = Brush.linearGradient(
        colors = listOf(palette.primaryBright, palette.primary, palette.primaryDeep),
    )

    Box(
        modifier = modifier
            .height(height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.48f
            }
            .shadow(14.dp, shape, ambientColor = palette.primary, spotColor = palette.primary)
            .clip(shape)
            .background(gradient, shape)
            .metallicRimBorder(
                cornerRadius = cornerRadius,
                strokeWidth = 1.dp,
                rimColor = palette.primaryBright,
                glow = 0.65f,
                tilt = tilt,
                time = time,
            )
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClick = {
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 20.dp),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = palette.onPrimary, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = text,
                color = palette.onPrimary,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.3.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
    pulsing: Boolean = false,
) {
    val textColor by animateColorAsState(
        targetValue = if (dotColor == OpticColors.TextMuted) OpticColors.TextSecondary else dotColor,
        animationSpec = OpticMotion.effectsFast(),
        label = "pillText",
    )
    val pulseTransition = rememberInfiniteTransition(label = "dotPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (pulsing) 0.28f else 1f,
        animationSpec = infiniteRepeatable(tween(750, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulseAlpha",
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(OpticColors.Glass)
            .border(0.8.dp, OpticColors.GlassHighlight.copy(alpha = 0.16f), CircleShape)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.5.dp)
                .graphicsLayer { alpha = pulseAlpha }
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text,
            color = textColor,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.7.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun TelemetryChip(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = OpticColors.TextPrimary,
    accentBackground: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    val base = modifier
        .clip(CircleShape)
        .background(accentBackground ?: OpticColors.Glass)
        .border(
            0.8.dp,
            if (accentBackground != null) color.copy(alpha = 0.35f) else OpticColors.GlassHighlight.copy(alpha = 0.14f),
            CircleShape,
        )
    val finalMod = if (onClick != null) base.clickable(onClick = onClick) else base
    Box(
        modifier = finalMod.padding(horizontal = 11.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = color,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.5.sp,
            maxLines = 1,
        )
    }
}

data class NavItemSpec(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val badgeColor: Color? = null,
)

@Composable
fun FloatingGlassNavBar(
    items: List<NavItemSpec>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    tilt: DeviceTilt,
    time: Float,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    val safeIndex = selectedIndex.coerceIn(0, items.lastIndex)
    val shape = RoundedCornerShape(28.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(20.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xEB1A1F29), Color(0xF5101319)),
                    ),
                )
                .metallicRimBorder(
                    cornerRadius = 28.dp,
                    strokeWidth = 1.dp,
                    rimColor = palette.primary,
                    glow = 0.25f,
                    tilt = tilt,
                    time = time,
                )
                .padding(5.dp),
        ) {
            val slotWidth = maxWidth / items.size
            val indicatorOffset by animateDpAsState(
                targetValue = slotWidth * safeIndex,
                animationSpec = OpticMotion.spatialBouncy(),
                label = "navPillOffset",
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                    .width(slotWidth)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(23.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                palette.primary.copy(alpha = 0.23f),
                                palette.primary.copy(alpha = 0.10f),
                            ),
                        ),
                    )
                    .border(
                        0.9.dp,
                        Brush.verticalGradient(
                            colors = listOf(palette.primaryBright.copy(alpha = 0.55f), Color.Transparent),
                        ),
                        RoundedCornerShape(23.dp),
                    ),
            )

            Row(modifier = Modifier.fillMaxSize()) {
                items.forEachIndexed { idx, item ->
                    val active = idx == safeIndex
                    val tint by animateColorAsState(
                        targetValue = if (active) OpticColors.TextPrimary else OpticColors.TextMuted,
                        animationSpec = OpticMotion.effectsFast(),
                        label = "navTint",
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (active) 1.08f else 0.96f,
                        animationSpec = OpticMotion.spatialBouncy(),
                        label = "navIconScale",
                    )
                    val interaction = remember { MutableInteractionSource() }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                onClick = {
                                    if (!active) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        onSelect(idx)
                                    }
                                },
                            ),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = item.label,
                                tint = if (active) palette.primaryBright else tint,
                                modifier = Modifier
                                    .size(21.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            if (item.badgeColor != null) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(item.badgeColor),
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.label,
                            color = tint,
                            fontSize = 10.5.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ExpressiveSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return
    val view = LocalView.current
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val outerShape = RoundedCornerShape(16.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(outerShape)
            .background(OpticColors.Surface)
            .border(1.dp, OpticColors.Border, outerShape)
            .padding(4.dp),
    ) {
        val segWidth = maxWidth / options.size
        val offset by animateDpAsState(
            targetValue = segWidth * safeIndex,
            animationSpec = OpticMotion.spatialBouncy(),
            label = "segOffset",
        )

        Box(
            modifier = Modifier
                .offset { IntOffset(offset.roundToPx(), 0) }
                .width(segWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xFF282E3B), Color(0xFF1D222D)),
                    ),
                )
                .border(
                    0.8.dp,
                    OpticColors.GlassHighlight.copy(alpha = 0.22f),
                    RoundedCornerShape(12.dp),
                ),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            options.forEachIndexed { idx, label ->
                val active = idx == safeIndex
                val color by animateColorAsState(
                    targetValue = if (active) OpticColors.TextPrimary else OpticColors.TextSecondary,
                    animationSpec = OpticMotion.effectsFast(),
                    label = "segColor",
                )
                val interaction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = {
                                if (!active) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    onSelect(idx)
                                }
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = color,
                        fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun CleanToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
) {
    val palette = LocalBrandPalette.current
    val view = LocalView.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onCheckedChange(!checked)
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            color = OpticColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        if (!badge.isNullOrBlank()) {
            TelemetryChip(
                text = badge,
                color = palette.primaryBright,
                accentBackground = palette.primaryDim,
            )
            Spacer(Modifier.width(10.dp))
        }
        Switch(
            checked = checked,
            onCheckedChange = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onCheckedChange(it)
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.onPrimary,
                checkedTrackColor = palette.primary,
                uncheckedThumbColor = OpticColors.TextSecondary,
                uncheckedTrackColor = OpticColors.SurfaceElevated,
                uncheckedBorderColor = OpticColors.BorderBright,
            ),
        )
    }
}

@Composable
fun InlinePagerControl(
    page: Int,
    totalPages: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TactileSurface(
            onClick = onPrev,
            enabled = page > 0,
            cornerRadius = 8.dp,
            backgroundColor = OpticColors.SurfaceElevated,
            borderColor = OpticColors.Border,
            haptic = HapticFeedbackConstants.CLOCK_TICK,
            modifier = Modifier.size(26.dp),
        ) {
            Text("‹", color = OpticColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            text = "${page + 1}/$totalPages",
            color = OpticColors.TextSecondary,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
        TactileSurface(
            onClick = onNext,
            enabled = page < totalPages - 1,
            cornerRadius = 8.dp,
            backgroundColor = OpticColors.SurfaceElevated,
            borderColor = OpticColors.Border,
            haptic = HapticFeedbackConstants.CLOCK_TICK,
            modifier = Modifier.size(26.dp),
        ) {
            Text("›", color = OpticColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun StudioHistogram(
    histogram: HistogramData?,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Canvas(
        modifier = modifier
            .clip(shape)
            .background(Color(0xCC0A0C10))
            .border(0.8.dp, OpticColors.GlassHighlight.copy(alpha = 0.14f), shape),
    ) {
        val pad = 5.dp.toPx()
        val left = pad
        val top = pad
        val w = size.width - pad * 2
        val h = size.height - pad * 2
        if (w <= 4f || h <= 4f) return@Canvas

        for (i in 1..3) {
            val gx = left + w * i / 4f
            drawLine(
                color = Color.White.copy(alpha = 0.08f),
                start = Offset(gx, top),
                end = Offset(gx, top + h),
                strokeWidth = 1f,
            )
        }

        val hist = histogram ?: return@Canvas
        var peak = 1
        for (i in 2..253) {
            if (hist.red[i] > peak) peak = hist.red[i]
            if (hist.green[i] > peak) peak = hist.green[i]
            if (hist.blue[i] > peak) peak = hist.blue[i]
            if (hist.luma[i] > peak) peak = hist.luma[i]
        }
        val peakF = peak.toFloat()

        fun drawChannel(bins: IntArray, fill: Color, stroke: Color?) {
            val path = Path()
            val baseY = top + h
            path.moveTo(left, baseY)
            val step = w / (bins.size - 1).coerceAtLeast(1)
            for (i in bins.indices) {
                val x = left + i * step
                val norm = (bins[i] / peakF).coerceIn(0f, 1f)
                val y = baseY - norm * h
                path.lineTo(x, y)
            }
            path.lineTo(left + w, baseY)
            path.close()
            drawPath(path, color = fill)
            if (stroke != null) {
                drawPath(path, color = stroke, style = Stroke(width = 1.2.dp.toPx()))
            }
        }

        drawChannel(hist.red, Color(0x5CE12534), null)
        drawChannel(hist.green, Color(0x5C00C48C), null)
        drawChannel(hist.blue, Color(0x5C3B82F6), null)
        drawChannel(hist.luma, Color(0x38FFFFFF), Color(0xD8F5F7FB))
    }
}
