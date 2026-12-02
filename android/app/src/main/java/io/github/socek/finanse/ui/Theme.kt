package io.github.socek.finanse.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Green = Color(0xFF1F6E54)

private val LightColors = lightColorScheme(
    primary = Green,
    secondary = Color(0xFF4C6358),
    tertiary = Color(0xFF3E6374),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8BD6B6),
    secondary = Color(0xFFB3CCBF),
    tertiary = Color(0xFFA6CCE0),
)

/** Kolory kwot: przychody i wydatki w każdym motywie. */
@Immutable
data class AmountColors(val income: Color, val expense: Color, val warning: Color)

val LocalAmountColors = staticCompositionLocalOf {
    AmountColors(Color(0xFF1B7F3B), Color(0xFFB3261E), Color(0xFF8A5A00))
}

@Composable
fun FinanseTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    val amounts = if (dark) {
        AmountColors(Color(0xFF7DDB94), Color(0xFFFFB4AB), Color(0xFFFFCC80))
    } else {
        AmountColors(Color(0xFF1B7F3B), Color(0xFFB3261E), Color(0xFF8A5A00))
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalAmountColors provides amounts) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
