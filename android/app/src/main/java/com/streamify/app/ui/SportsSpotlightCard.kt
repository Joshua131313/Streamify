package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.streamify.app.data.Game

/** The approved Soft spotlight surface, shared by team and tennis cards. */
@Composable
internal fun SportsSpotlightCard(game: Game, modifier: Modifier = Modifier, onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val dark = ink.luminance() > .5f
    val away = spotlightColor(game.away.primaryColorHex, Color(0xFF6A779C))
    val home = spotlightColor(game.home.primaryColorHex, Color(0xFF806982))
    Surface(onClick = hapticClick(onClick), modifier = modifier, shape = RoundedCornerShape(20.dp),
        color = Color.Transparent, shadowElevation = 3.dp, border = BorderStroke(.7.dp, ink.copy(alpha = if (dark) .07f else .09f))) {
        Box {
            Canvas(Modifier.matchParentSize()) {
                drawRect(Brush.linearGradient(if (dark) listOf(Color(0xFF202026), Color(0xFF19191F))
                    else listOf(Color.White, Color(0xFFF6F5F8)), start = Offset.Zero, end = Offset(size.width, size.height)))
                val radius = maxOf(size.width * .78f, size.height * .95f)
                drawRect(Brush.radialGradient(listOf(away.copy(alpha = if (dark) .12f else .07f), Color.Transparent),
                    center = Offset.Zero, radius = radius))
                drawRect(Brush.radialGradient(listOf(home.copy(alpha = if (dark) .10f else .06f), Color.Transparent),
                    center = Offset(size.width, 0f), radius = radius))
            }
            content()
        }
    }
}

private fun spotlightColor(value: String?, fallback: Color): Color = value?.trim()?.removePrefix("#")
    ?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.toLongOrNull(16)
    ?.let { Color((0xFF000000L or it).toInt()) } ?: fallback
