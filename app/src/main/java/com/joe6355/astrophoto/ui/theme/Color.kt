package com.joe6355.astrophoto.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

object AstroColors {
    val LightBackground = Color(0xFFEDF4F5)
    val LightSurface = Color(0xFFFFFFFF)
    val LightSurfaceElevated = Color(0xFFDCE9E9)
    val LightPrimary = Color(0xFF166958)
    val LightOnPrimary = Color(0xFFFFFFFF)
    val LightPrimaryContainer = Color(0xFFD4EDE4)
    val LightOnPrimaryContainer = Color(0xFF102E25)
    val LightSecondary = Color(0xFF006875)
    val LightOnSecondary = Color(0xFFFFFFFF)
    val LightSecondaryContainer = Color(0xFFA6EEFA)
    val LightOnSecondaryContainer = Color(0xFF001F24)
    val LightSuccess = Color(0xFF28633F)
    val LightOnSuccess = Color(0xFFFFFFFF)
    val LightError = Color(0xFFBA1A1A)
    val LightOnError = Color(0xFFFFFFFF)
    val LightTextPrimary = Color(0xFF173337)
    val LightTextSecondary = Color(0xFF4D6A70)
    val LightOutline = Color(0xFF6B8588)
    val LightOutlineSubtle = Color(0xFFC5DADA)
    val LightScrim = Color(0x66000000)

    val Background = Color(0xFF081216)
    val BackgroundVeryDark = Color(0xFF020306)
    val Surface = Color(0xFF112126)
    val SurfaceVeryDark = Color(0xFF070B12)
    val SurfaceElevated = Color(0xFF1B3540)
    val SurfaceBright = Color(0xFF294D58)
    val Primary = Color(0xFF9EF0CD)
    val OnPrimary = Color(0xFF102E25)
    val PrimaryContainer = Color(0xFF143C32)
    val OnPrimaryContainer = Color(0xFFC8F1E0)
    val Secondary = Color(0xFF78D8E8)
    val OnSecondary = Color(0xFF052F37)
    val SecondaryContainer = Color(0xFF153F49)
    val OnSecondaryContainer = Color(0xFFC5F4FC)
    val Success = Color(0xFF82C9A0)
    val SuccessSurface = Color(0xFF123024)
    val OnSuccess = Color(0xFF0B3921)
    val Warning = Color(0xFFFFC66D)
    val WarningSurface = Color(0xFF332713)
    val Error = Color(0xFFFFB4AB)
    val ErrorSurface = Color(0xFF341A1C)
    val OnError = Color(0xFF5F1412)
    val Destructive = Color(0xFFD32F2F)
    val OnDestructive = Color(0xFFFFFFFF)
    val TextPrimary = Color(0xFFEBF5F4)
    val TextSecondary = Color(0xFFB9CFD4)
    val Disabled = Color(0xFF737E90)
    val Outline = Color(0xFF66878C)
    val OutlineSubtle = Color(0xFF365560)
    val Scrim = Color(0xB3000308)

    val RedNightBackground = Color(0xFF000000)
    val RedNightSurface = Color(0xFF090000)
    val RedNightSurfaceElevated = Color(0xFF190403)
    val RedNightPrimary = Color(0xFFFF6B5E)
    val RedNightOnPrimary = Color(0xFF320200)
    val RedNightPrimaryContainer = Color(0xFF4A0B07)
    val RedNightOnPrimaryContainer = Color(0xFFFFB4AB)
    val RedNightSecondary = Color(0xFFFF8A80)
    val RedNightOnSecondary = Color(0xFF3B0300)
    val RedNightSecondaryContainer = Color(0xFF52110C)
    val RedNightOnSecondaryContainer = Color(0xFFFFDAD6)
    val RedNightTextPrimary = Color(0xFFFF8A80)
    val RedNightTextSecondary = Color(0xFFDB6B62)
    val RedNightOutline = Color(0xFF9F4942)
    val RedNightOutlineSubtle = Color(0xFF4A211E)
    val RedNightScrim = Color(0xE6000000)
}

const val ASTRO_DESIGN_SYSTEM_NAME = "AstroPhoto Orbit Depth"

internal val ColorScheme.warning: Color get() = when (primary) {
    AstroColors.LightPrimary -> Color(0xFF824800)
    AstroColors.RedNightPrimary -> AstroColors.RedNightOnPrimaryContainer
    else -> AstroColors.Warning
}

/** Status values are also used by non-Compose diagnostics. Resolve them at display time. */
internal fun ColorScheme.statusColor(color: Color): Color = when (color) {
    AstroColors.Success -> tertiary
    AstroColors.Warning -> warning
    AstroColors.Error -> error
    AstroColors.TextSecondary -> onSurfaceVariant
    AstroColors.Secondary -> secondary
    else -> color
}

internal fun ColorScheme.statusSurface(color: Color): Color = lerp(surface, statusColor(color), 0.08f)
