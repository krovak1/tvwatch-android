package cz.marek.tvwatch

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF0E1320)
val Surface1 = Color(0xFF161C2D)
val Surface2 = Color(0xFF1F2740)
val Accent = Color(0xFF4C8DFF)
val Ok = Color(0xFF3DDC84)
val Bad = Color(0xFFFF5C5C)
val Dim = Color(0xFF8A93AB)

private val Scheme = darkColorScheme(
    primary = Accent, onPrimary = Color.White,
    background = Bg, onBackground = Color(0xFFE8ECF6),
    surface = Surface1, onSurface = Color(0xFFE8ECF6),
    surfaceVariant = Surface2, onSurfaceVariant = Dim,
    secondaryContainer = Color(0xFF28365C), onSecondaryContainer = Color.White,
    error = Bad,
)

@Composable
fun TVTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = Scheme, content = content)
