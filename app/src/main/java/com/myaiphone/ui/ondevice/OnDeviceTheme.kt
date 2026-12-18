package com.myaiphone.ui.ondevice

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Brand tokens shared with the XML theme (indigo / mint / amber on near-black). */
object OnDeviceColors {
    val Indigo = Color(0xFF4C6FFF)
    val IndigoDark = Color(0xFF2F4FD8)
    val Mint = Color(0xFF22D3A6)
    val Violet = Color(0xFFB18CFF)
    val Amber = Color(0xFFFFB84D)
    val Red = Color(0xFFFF5C6C)
    val Night = Color(0xFF0A0E14)
    val NightSurface = Color(0xFF121822)
    val NightOutline = Color(0xFF27303F)
    val Paper = Color(0xFFF7F8FC)
}

private val DarkScheme = darkColorScheme(
    primary = OnDeviceColors.Indigo,
    onPrimary = Color.White,
    secondary = OnDeviceColors.Mint,
    tertiary = OnDeviceColors.Violet,
    background = OnDeviceColors.Night,
    surface = OnDeviceColors.NightSurface,
    surfaceVariant = OnDeviceColors.NightSurface,
    outline = OnDeviceColors.NightOutline,
    error = OnDeviceColors.Red
)

private val LightScheme = lightColorScheme(
    primary = OnDeviceColors.IndigoDark,
    onPrimary = Color.White,
    secondary = Color(0xFF0E9C7B),
    tertiary = Color(0xFF6D4FD8),
    background = OnDeviceColors.Paper,
    surface = Color.White,
    error = Color(0xFFB3261E)
)

@Composable
fun OnDeviceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkScheme else LightScheme,
        content = content
    )
}
