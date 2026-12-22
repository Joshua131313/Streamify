package com.streamify.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import com.streamify.app.data.Game
import com.streamify.app.data.postgameWatchUntil
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant

/** Only a visible, still-watchable final needs a timer. */
@Composable
internal fun rememberSportsCanWatch(game: Game): Boolean {
    if (game.state != "post") return game.canWatch()
    val expires = game.postgameWatchUntil(Instant.now()) ?: return false
    return produceState(true, game.key, expires) {
        value = true
        delay(Duration.between(Instant.now(), expires).toMillis().coerceAtLeast(1))
        value = false
    }.value
}
