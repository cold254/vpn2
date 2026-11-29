package com.coldplay.sshtunnel

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Status colours: teal for a live tunnel, amber while working, red for problems. */
object Ui {
    val Ok = Color(0xFF2DD4BF)
    val Warn = Color(0xFFFBBF24)
    val Bad = Color(0xFFFF6B6B)
    val Idle = Color(0xFF64748B)
}

private val Scheme = darkColorScheme(
    primary = Color(0xFF7DB4FF),
    onPrimary = Color(0xFF05192F),
    secondary = Color(0xFF2DD4BF),
    background = Color(0xFF0A1020),
    onBackground = Color(0xFFE8EEF8),
    surface = Color(0xFF0A1020),
    onSurface = Color(0xFFE8EEF8),
    surfaceVariant = Color(0xFF111A2E),
    onSurfaceVariant = Color(0xFF8C9BB5),
    outline = Color(0xFF1F2B45),
    outlineVariant = Color(0xFF1F2B45),
    error = Color(0xFFFF6B6B)
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Scheme,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(22.dp)
        ),
        content = content
    )
}
