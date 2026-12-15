package io.github.bakaakari.opticlink.design.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.bakaakari.opticlink.api.CameraBrand

/** Shared Obsidian Studio base palette + multi-brand accent tokens. */
object OpticColors {
    val Void = Color(0xFF07080A)
    val Bg = Color(0xFF0B0C0E)
    val Surface = Color(0xFF13161C)
    val SurfaceElevated = Color(0xFF1B2029)
    val SurfaceHero = Color(0xFF0F1218)
    val Glass = Color(0xCC141820)
    val GlassHighlight = Color(0x38FFFFFF)
    val Border = Color(0xFF242A36)
    val BorderBright = Color(0xFF394254)

    val TextPrimary = Color(0xFFF5F7FB)
    val TextSecondary = Color(0xFF949EB1)
    val TextMuted = Color(0xFF5D6678)

    // Fujifilm rangefinder / medium-format tokens
    val Emerald = Color(0xFF00C48C)
    val EmeraldBright = Color(0xFF34E8B2)
    val EmeraldDeep = Color(0xFF067A59)
    val EmeraldDim = Color(0x2600C48C)
    val Brass = Color(0xFFC8A45D)
    val BrassBright = Color(0xFFE6C886)
    val BrassDim = Color(0x26C8A45D)
    val Vermilion = Color(0xFFD93829)
    val VermilionBright = Color(0xFFFF6154)
    val VermilionDim = Color(0x2ED93829)

    // Panasonic LUMIX / Leica crimson tokens
    val Crimson = Color(0xFFE12534)
    val CrimsonBright = Color(0xFFFF525F)
    val CrimsonDeep = Color(0xFF9B111D)
    val CrimsonDim = Color(0x2EE12534)

    // Universal / USB-C / Caution tokens
    val Amber = Color(0xFFF59E0B)
    val AmberBright = Color(0xFFFBBF24)
    val AmberDeep = Color(0xFFB45309)
    val AmberDim = Color(0x26F59E0B)
}

@Immutable
data class BrandPalette(
    val brand: CameraBrand,
    val primary: Color,
    val primaryBright: Color,
    val primaryDeep: Color,
    val primaryDim: Color,
    val secondary: Color,
    val secondaryBright: Color,
    val secondaryDim: Color,
    val shutterRing: Color,
    val shutterRingBright: Color,
    val shutterRingDeep: Color,
    val coatingA: Color,
    val coatingB: Color,
    val onPrimary: Color,
) {
    companion object {
        val Fujifilm = BrandPalette(
            brand = CameraBrand.FUJIFILM,
            primary = OpticColors.Emerald,
            primaryBright = OpticColors.EmeraldBright,
            primaryDeep = OpticColors.EmeraldDeep,
            primaryDim = OpticColors.EmeraldDim,
            secondary = OpticColors.Brass,
            secondaryBright = OpticColors.BrassBright,
            secondaryDim = OpticColors.BrassDim,
            shutterRing = OpticColors.Vermilion,
            shutterRingBright = OpticColors.VermilionBright,
            shutterRingDeep = Color(0xFF8C1C12),
            coatingA = OpticColors.Brass,
            coatingB = OpticColors.Emerald,
            onPrimary = OpticColors.Void,
        )

        val Lumix = BrandPalette(
            brand = CameraBrand.LUMIX,
            primary = OpticColors.Crimson,
            primaryBright = OpticColors.CrimsonBright,
            primaryDeep = OpticColors.CrimsonDeep,
            primaryDim = OpticColors.CrimsonDim,
            secondary = OpticColors.Amber,
            secondaryBright = OpticColors.AmberBright,
            secondaryDim = OpticColors.AmberDim,
            shutterRing = OpticColors.Crimson,
            shutterRingBright = OpticColors.CrimsonBright,
            shutterRingDeep = OpticColors.CrimsonDeep,
            coatingA = OpticColors.Crimson,
            coatingB = OpticColors.Emerald,
            onPrimary = Color.White,
        )

        val UsbCard = BrandPalette(
            brand = CameraBrand.USB_CARD,
            primary = OpticColors.Amber,
            primaryBright = OpticColors.AmberBright,
            primaryDeep = OpticColors.AmberDeep,
            primaryDim = OpticColors.AmberDim,
            secondary = OpticColors.Emerald,
            secondaryBright = OpticColors.EmeraldBright,
            secondaryDim = OpticColors.EmeraldDim,
            shutterRing = OpticColors.Amber,
            shutterRingBright = OpticColors.AmberBright,
            shutterRingDeep = OpticColors.AmberDeep,
            coatingA = OpticColors.Amber,
            coatingB = OpticColors.Emerald,
            onPrimary = OpticColors.Void,
        )

        fun forBrand(brand: CameraBrand): BrandPalette = when (brand) {
            CameraBrand.FUJIFILM -> Fujifilm
            CameraBrand.LUMIX -> Lumix
            CameraBrand.USB_CARD -> UsbCard
        }
    }
}

val LocalBrandPalette = staticCompositionLocalOf { BrandPalette.Fujifilm }

/**
 * Material 3 Expressive-aligned physics motion tokens:
 * - Spatial springs allow controlled tactile overshoot for position, size, and scale.
 * - Effects springs are critically damped (1.0f) so opacity and color never shimmer.
 */
object OpticMotion {
    fun <T> spatialFast(): SpringSpec<T> = spring(
        dampingRatio = 0.72f,
        stiffness = 780f,
    )

    fun <T> spatialDefault(): SpringSpec<T> = spring(
        dampingRatio = 0.78f,
        stiffness = 380f,
    )

    fun <T> spatialBouncy(): SpringSpec<T> = spring(
        dampingRatio = 0.60f,
        stiffness = 460f,
    )

    fun <T> effectsFast(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 1100f,
    )

    fun <T> effectsDefault(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 500f,
    )
}

private val StudioTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 23.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.5.sp,
        lineHeight = 21.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        letterSpacing = 0.6.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 10.5.sp,
        letterSpacing = 0.8.sp,
    ),
)

/**
 * Brand-adaptive Obsidian Studio theme with critically-damped smooth palette morphing
 * whenever the user switches between Fujifilm, Panasonic Lumix, and USB-C Reader modes.
 */
@Composable
fun OpticLinkTheme(
    brand: CameraBrand = CameraBrand.FUJIFILM,
    content: @Composable () -> Unit,
) {
    val target = BrandPalette.forBrand(brand)
    val primary by animateColorAsState(target.primary, OpticMotion.effectsDefault(), label = "brandPrimary")
    val primaryBright by animateColorAsState(target.primaryBright, OpticMotion.effectsDefault(), label = "brandPrimaryBright")
    val primaryDeep by animateColorAsState(target.primaryDeep, OpticMotion.effectsDefault(), label = "brandPrimaryDeep")
    val primaryDim by animateColorAsState(target.primaryDim, OpticMotion.effectsDefault(), label = "brandPrimaryDim")
    val secondary by animateColorAsState(target.secondary, OpticMotion.effectsDefault(), label = "brandSecondary")
    val secondaryBright by animateColorAsState(target.secondaryBright, OpticMotion.effectsDefault(), label = "brandSecondaryBright")
    val secondaryDim by animateColorAsState(target.secondaryDim, OpticMotion.effectsDefault(), label = "brandSecondaryDim")
    val shutterRing by animateColorAsState(target.shutterRing, OpticMotion.effectsDefault(), label = "brandRing")
    val shutterRingBright by animateColorAsState(target.shutterRingBright, OpticMotion.effectsDefault(), label = "brandRingBright")
    val shutterRingDeep by animateColorAsState(target.shutterRingDeep, OpticMotion.effectsDefault(), label = "brandRingDeep")
    val coatingA by animateColorAsState(target.coatingA, OpticMotion.effectsDefault(), label = "brandCoatA")
    val coatingB by animateColorAsState(target.coatingB, OpticMotion.effectsDefault(), label = "brandCoatB")

    val animatedPalette = BrandPalette(
        brand = brand,
        primary = primary,
        primaryBright = primaryBright,
        primaryDeep = primaryDeep,
        primaryDim = primaryDim,
        secondary = secondary,
        secondaryBright = secondaryBright,
        secondaryDim = secondaryDim,
        shutterRing = shutterRing,
        shutterRingBright = shutterRingBright,
        shutterRingDeep = shutterRingDeep,
        coatingA = coatingA,
        coatingB = coatingB,
        onPrimary = target.onPrimary,
    )

    val colorScheme = darkColorScheme(
        primary = primary,
        onPrimary = target.onPrimary,
        primaryContainer = primaryDim,
        onPrimaryContainer = primaryBright,
        secondary = secondary,
        onSecondary = OpticColors.Void,
        secondaryContainer = secondaryDim,
        onSecondaryContainer = secondaryBright,
        tertiary = OpticColors.Amber,
        onTertiary = OpticColors.Void,
        background = OpticColors.Bg,
        onBackground = OpticColors.TextPrimary,
        surface = OpticColors.Surface,
        onSurface = OpticColors.TextPrimary,
        surfaceVariant = OpticColors.SurfaceElevated,
        onSurfaceVariant = OpticColors.TextSecondary,
        surfaceContainer = OpticColors.Surface,
        surfaceContainerHigh = OpticColors.SurfaceElevated,
        surfaceContainerLowest = OpticColors.Void,
        outline = OpticColors.Border,
        outlineVariant = OpticColors.BorderBright,
    )

    CompositionLocalProvider(LocalBrandPalette provides animatedPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = StudioTypography,
            content = content,
        )
    }
}
