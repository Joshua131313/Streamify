package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                    shape: Shape = RoundedCornerShape(12.dp),
                    border: BorderStroke? = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .08f)),
                    colors: ButtonColors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .6f),
                        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f)),
                    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    content: @Composable RowScope.() -> Unit) {
    Button(hapticClick(onClick), modifier.excludeSportsDaySwipe(), enabled, shape = shape, border = border,
        colors = colors,
        contentPadding = contentPadding) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)) { content() }
    }
}
