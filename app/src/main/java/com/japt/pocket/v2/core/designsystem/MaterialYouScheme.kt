package com.japt.pocket.v2.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.japt.pocket.v2.data.prefs.LabeledEnum
import com.materialkolor.dynamiccolor.DynamicColor
import com.materialkolor.dynamiccolor.MaterialDynamicColors
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.DynamicScheme
import com.materialkolor.scheme.SchemeContent
import com.materialkolor.scheme.SchemeExpressive
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.scheme.SchemeVibrant

enum class SchemeVariant(override val labelZh: String) : LabeledEnum {
    EXPRESSIVE("表现力"),
    TONAL_SPOT("标准"),
    VIBRANT("鲜艳"),
    CONTENT("内容色"),
}

object MaterialYouScheme {

    const val DEFAULT_CONTRAST = 0.0

    fun fromSeed(
        seedArgb: Int,
        dark: Boolean,
        variant: SchemeVariant = SchemeVariant.EXPRESSIVE,
        contrastLevel: Double = DEFAULT_CONTRAST,
    ): ColorScheme {
        val scheme = dynamicScheme(seedArgb, dark, variant, contrastLevel)
        val colors = MaterialDynamicColors()
        fun role(color: DynamicColor): Color = Color(color.getArgb(scheme))
        return ColorScheme(
            primary = role(colors.primary()),
            onPrimary = role(colors.onPrimary()),
            primaryContainer = role(colors.primaryContainer()),
            onPrimaryContainer = role(colors.onPrimaryContainer()),
            inversePrimary = role(colors.inversePrimary()),
            secondary = role(colors.secondary()),
            onSecondary = role(colors.onSecondary()),
            secondaryContainer = role(colors.secondaryContainer()),
            onSecondaryContainer = role(colors.onSecondaryContainer()),
            tertiary = role(colors.tertiary()),
            onTertiary = role(colors.onTertiary()),
            tertiaryContainer = role(colors.tertiaryContainer()),
            onTertiaryContainer = role(colors.onTertiaryContainer()),
            background = role(colors.background()),
            onBackground = role(colors.onBackground()),
            surface = role(colors.surface()),
            onSurface = role(colors.onSurface()),
            surfaceVariant = role(colors.surfaceVariant()),
            onSurfaceVariant = role(colors.onSurfaceVariant()),
            surfaceTint = role(colors.surfaceTint()),
            inverseSurface = role(colors.inverseSurface()),
            inverseOnSurface = role(colors.inverseOnSurface()),
            surfaceBright = role(colors.surfaceBright()),
            surfaceDim = role(colors.surfaceDim()),
            surfaceContainer = role(colors.surfaceContainer()),
            surfaceContainerHigh = role(colors.surfaceContainerHigh()),
            surfaceContainerHighest = role(colors.surfaceContainerHighest()),
            surfaceContainerLow = role(colors.surfaceContainerLow()),
            surfaceContainerLowest = role(colors.surfaceContainerLowest()),
            error = role(colors.error()),
            onError = role(colors.onError()),
            errorContainer = role(colors.errorContainer()),
            onErrorContainer = role(colors.onErrorContainer()),
            outline = role(colors.outline()),
            outlineVariant = role(colors.outlineVariant()),
            scrim = role(colors.scrim()),
        )
    }

    internal fun dynamicScheme(
        seedArgb: Int,
        dark: Boolean,
        variant: SchemeVariant,
        contrastLevel: Double,
    ): DynamicScheme {
        val hct = Hct.fromInt(seedArgb)
        return when (variant) {
            SchemeVariant.EXPRESSIVE -> SchemeExpressive(hct, dark, contrastLevel)
            SchemeVariant.TONAL_SPOT -> SchemeTonalSpot(hct, dark, contrastLevel)
            SchemeVariant.VIBRANT -> SchemeVibrant(hct, dark, contrastLevel)
            SchemeVariant.CONTENT -> SchemeContent(hct, dark, contrastLevel)
        }
    }
}
