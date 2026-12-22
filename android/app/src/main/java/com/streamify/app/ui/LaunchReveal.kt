package com.streamify.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.R

/** Continue the native launch mark, then hand off as soon as the first screen is composed. */
@Composable
fun LaunchReveal(animate: Boolean, content: @Composable () -> Unit) {
    var finished by rememberSaveable { mutableStateOf(!animate || !ValueAnimator.areAnimatorsEnabled()) }
    val opacity = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        if (!finished) {
            // No minimum display time or network gate. Compose also honors the system's
            // animator duration scale; disabled animations skip this overlay entirely.
            opacity.animateTo(0f, tween(220, easing = LinearOutSlowInEasing))
            finished = true
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(if (!finished) Modifier.clearAndSetSemantics { } else Modifier)) { content() }
        if (!finished) {
            Box(Modifier.fillMaxSize()
                .graphicsLayer { alpha = opacity.value }
                .background(colorResource(R.color.streamify_launch_background))
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
                contentAlignment = Alignment.Center) {
                // Keep the mark centered at the same size as the native splash so it
                // does not jump when Android removes its starting window.
                Image(painterResource(R.drawable.streamify_logo), null,
                    Modifier.size(dimensionResource(R.dimen.streamify_launch_logo_size)))
                Text("STREAMIFY", modifier = Modifier.offset(y = 71.dp), color = Color.White,
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 4.sp,
                    maxLines = 1)
            }
        }
    }
}
