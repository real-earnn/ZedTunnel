package org.silentvpn.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

object SilentGradients {
    val connected: Brush
        get() = Brush.linearGradient(
            colors = listOf(SilentViolet, SilentHotPink, SilentLime),
            start = Offset(0f, 0f),
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )

    private val sessionPalettes: List<List<Color>> = listOf(
        listOf(SilentViolet, SilentHotPink, SilentLime),
        listOf(ZedDeepViolet, SilentViolet, SilentCyan),
        listOf(SilentHotPink, SilentViolet, SilentCyan),
        listOf(SilentViolet, SilentCyan, SilentLime),
        listOf(ZedDeepViolet, SilentHotPink, SilentViolet),
    )

    fun forSession(sessionId: Int): Brush = Brush.linearGradient(
        colors = paletteFor(sessionId),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
    )

    private fun paletteFor(sessionId: Int): List<Color> =
        sessionPalettes[((sessionId % sessionPalettes.size) + sessionPalettes.size) % sessionPalettes.size]

    fun connectedStops(sessionId: Int): List<Color> =
        listOf(ZedDeepViolet) + paletteFor(sessionId)

    val connectingStops: List<Color> = listOf(ZedDeepViolet, SilentViolet, SilentHotPink)

    val idle: Brush
        get() = Brush.linearGradient(
            colors = listOf(ZedDeepViolet, SilentViolet, SilentHotPink.copy(alpha = 0.7f)),
            start = Offset(0f, 0f),
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )

    val connecting: Brush
        get() = Brush.linearGradient(
            colors = listOf(SilentViolet, SilentCyan, SilentLime),
            start = Offset(0f, 0f),
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
}
