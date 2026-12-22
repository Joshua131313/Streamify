package com.streamify.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.R
import com.streamify.app.data.AppProfile
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun AppHeader(title: String, search: () -> Unit, library: () -> Unit, account: () -> Unit, settings: () -> Unit, profiles: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(60.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.streamify_logo), "Streamify", Modifier.size(30.dp))
        Text(title, Modifier.weight(1f).padding(start = 10.dp), fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = hapticClick(search), modifier = Modifier.size(44.dp)) { Icon(Icons.Outlined.Search, "Search", Modifier.size(25.dp)) }
        com.streamify.app.downloads.DownloadsToolbarButton()
        Box {
            IconButton(onClick = hapticClick { menu = true }, modifier = Modifier.size(44.dp)) { Icon(Icons.Rounded.MoreVert, "More options", Modifier.size(25.dp)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Switch profiles") }, leadingIcon = { Icon(Icons.Outlined.SwitchAccount, null) }, onClick = hapticClick { menu = false; profiles() })
                DropdownMenuItem(text = { Text("Account") }, leadingIcon = { Icon(Icons.Outlined.PersonOutline, null) }, onClick = hapticClick { menu = false; account() })
                DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Outlined.Settings, null) }, onClick = hapticClick { menu = false; settings() })
            }
        }
    }
}

/** Floating navigation stays above the feed. Only a contact on this pill can
 * scrub tabs; pages do not change until release, and taps remain immediate. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun StreamifyBottomBar(selected: String, modifier: Modifier = Modifier, profile: AppProfile? = null,
    profiles: List<AppProfile> = emptyList(), onProfile: (String) -> Unit = {}, switchProfiles: () -> Unit = {}, onDoubleTap: () -> Unit = {}, select: (String) -> Unit) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val density = LocalDensity.current
    val tabs = listOf(Triple("Home", "Home", Icons.Outlined.Home), Triple("Sports", "Sports", Icons.Outlined.SportsBasketball),
        Triple("Browse", "Search", Icons.Outlined.Search), Triple("Library", "My list", Icons.Outlined.PersonOutline))
    val dark = Canvas.luminance() < .5f
    val foreground = MaterialTheme.colorScheme.onSurface
    val currentSelected by rememberUpdatedState(selected)
    val currentSelect by rememberUpdatedState(select)
    val currentProfile by rememberUpdatedState(onProfile)
    var lastTap by remember { mutableStateOf<String?>(null) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    var dragCenter by remember { mutableStateOf<Float?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var quickProfiles by remember { mutableStateOf(false) }
    var pressedProfile by remember { mutableStateOf<String?>(null) }
    val profileBounds = remember { mutableMapOf<String, Rect>() }
    val focused = preview ?: selected

    Box(modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
        .padding(horizontal = 40.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 400.dp).fillMaxWidth(), shape = RoundedCornerShape(29.dp),
            color = if (dark) Color(0xFF1C1B20).copy(alpha = .86f) else MaterialTheme.colorScheme.surface.copy(alpha = .96f),
            border = BorderStroke(.5.dp, foreground.copy(alpha = .10f)), shadowElevation = 4.dp, tonalElevation = 0.dp) {
            BoxWithConstraints(Modifier.fillMaxWidth().height(58.dp)) {
                val cellWidth = (maxWidth - 8.dp) / 4
                val slot = with(density) { cellWidth.toPx() }
                val committedIndex = tabs.indexOfFirst { it.first == selected }.coerceAtLeast(0)
                val center = dragCenter ?: ((committedIndex + .5f) * slot)
                Box(Modifier.offset { IntOffset((with(density) { 4.dp.toPx() } + center - slot / 2).roundToInt(), with(density) { 2.dp.roundToPx() }) }
                    .width(cellWidth).height(54.dp).clip(RoundedCornerShape(26.dp))
                    .background(foreground.copy(alpha = if (dark) .12f else .075f))
                    .background(Brush.linearGradient(listOf(Color.White.copy(alpha = if (dark) .065f else .23f), Color.Transparent))))
                Row(Modifier.fillMaxSize().selectableGroup().padding(horizontal = 4.dp, vertical = 2.dp)
                    .pointerInput(density.density) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val slotPx = size.width / 4f
                            val origin = (down.position.x / slotPx).toInt().coerceIn(0, 3)
                            var accepted = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (event.changes.count { it.pressed } > 1 || (change.isConsumed && !accepted)) break
                                    val delta = change.position - down.position
                                    if (!change.pressed) {
                                        if (accepted) {
                                            change.consume()
                                            val withinBar = change.position.y >= -44 * density.density && change.position.y <= size.height + 44 * density.density
                                            if (withinBar) currentSelect(preview ?: currentSelected)
                                        }
                                        break
                                    }
                                    if (!accepted && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) >= abs(delta.x)) {
                                        change.consume() // Cancel the originating button as well as the scrub.
                                        break
                                    }
                                    if (!accepted) accepted = abs(delta.x) > viewConfiguration.touchSlop && abs(delta.x) > abs(delta.y)
                                    if (accepted) {
                                        change.consume()
                                        val x = ((origin + .5f) * slotPx + delta.x).coerceIn(slotPx / 2, size.width - slotPx / 2)
                                        val candidate = tabs[(x / slotPx).toInt().coerceIn(0, 3)].first
                                        if (candidate != (preview ?: currentSelected)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        dragging = true; dragCenter = x; preview = candidate
                                    }
                                }
                            } finally { dragging = false; dragCenter = null; preview = null }
                        }
                    }) {
                    tabs.forEach { (name, label, icon) ->
                        val primary = focused == name
                        val active = selected == name
                        val tint = if (primary) foreground else foreground.copy(alpha = if (dark) .5f else .65f)
                        Box(Modifier.weight(1f)) {
                            Column(Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(24.dp))
                                .semantics { this.selected = active }
                                .combinedClickable(role = Role.Tab, onLongClickLabel = if (name == "Library" && profiles.isNotEmpty()) "Switch profiles" else null,
                                    onLongClick = if (name == "Library" && profiles.isNotEmpty()) ({
                                        if (!dragging) { haptics.performHapticFeedback(HapticFeedbackType.LongPress); quickProfiles = true }
                                    }) else null,
                                    onClick = { if (!dragging) {
                                        if (!active) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        val now = android.os.SystemClock.uptimeMillis()
                                        if (active && lastTap == name && now - lastTapAt <= 350) {
                                            lastTap = null; lastTapAt = 0L; onDoubleTap()
                                        } else { lastTap = name; lastTapAt = now }
                                        select(name)
                                    } }), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                if (name == "Library" && profile != null) ProfileAvatarImage(profile.avatar, "${profile.name} profile", Modifier.size(25.dp))
                                else if (name == "Library") Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(StreamRed), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Person, null, Modifier.size(18.dp), tint = Color.White)
                                } else Icon(if (name == "Home" && primary) Icons.Rounded.Home else icon, null, Modifier.size(24.dp), tint = tint)
                                Spacer(Modifier.height(2.dp))
                                Text(label, color = tint, fontSize = 10.sp, lineHeight = 12.sp,
                                    fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (name == "Library") DropdownMenu(expanded = quickProfiles,
                                onDismissRequest = { quickProfiles = false; pressedProfile = null },
                                modifier = Modifier.width(232.dp).trackProfileRows(profileBounds, preview = { pressedProfile = it }, commit = { id ->
                                    quickProfiles = false; pressedProfile = null; currentProfile(id)
                                }),
                                offset = androidx.compose.ui.unit.DpOffset(0.dp, (-8).dp), shape = RoundedCornerShape(22.dp),
                                containerColor = if (dark) Color(0xFF29272F) else MaterialTheme.colorScheme.surface) {
                                Column {
                                    Text("Switch profile", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), color = foreground.copy(alpha = .65f), style = MaterialTheme.typography.labelMedium)
                                    profiles.forEach { option ->
                                        val interaction = remember(option.id) { MutableInteractionSource() }
                                        val hovered by interaction.collectIsHoveredAsState()
                                        val highlighted = hovered || pressedProfile == option.id
                                        DropdownMenuItem(text = { Text(option.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium) },
                                            modifier = Modifier.padding(horizontal = 6.dp).clip(RoundedCornerShape(14.dp))
                                                .background(foreground.copy(alpha = if (highlighted) .15f else if (option.id == profile?.id) .07f else 0f))
                                                .hoverable(interaction).onGloballyPositioned { profileBounds[option.id] = it.boundsInWindow() }
                                                .semantics { this.selected = option.id == profile?.id },
                                            leadingIcon = { ProfileAvatarImage(option.avatar, null, Modifier.size(34.dp)) },
                                            trailingIcon = { if (option.id == profile?.id) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) },
                                            onClick = hapticClick { quickProfiles = false; pressedProfile = null; onProfile(option.id) })
                                    }
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = foreground.copy(alpha = .1f))
                                    DropdownMenuItem(text = { Text("Manage profiles") }, leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(22.dp)) },
                                        onClick = hapticClick { quickProfiles = false; switchProfiles() })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Native menu taps/hover remain available. Once a row drag crosses touch slop,
 * this single owner previews rows and commits at most one on release. */
@Composable
private fun Modifier.trackProfileRows(bounds: Map<String, Rect>, preview: (String?) -> Unit, commit: (String) -> Unit): Modifier {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val currentPreview by rememberUpdatedState(preview)
    val currentCommit by rememberUpdatedState(commit)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    return onGloballyPositioned { coordinates = it }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fun candidate(position: androidx.compose.ui.geometry.Offset): String? = coordinates?.takeIf { it.isAttached }
                ?.localToWindow(position)?.let { point -> bounds.entries.firstOrNull { it.value.contains(point) }?.key }
            var last = candidate(down.position) ?: return@awaitEachGesture
            var accepted = false
            currentPreview(last)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1 || (change.isConsumed && !accepted)) break
                    if (!change.pressed) {
                        if (accepted) {
                            change.consume()
                            candidate(change.position)?.let { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); currentCommit(it) }
                        }
                        break
                    }
                    if (!accepted) accepted = (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                    if (accepted) {
                        change.consume()
                        val next = candidate(change.position)
                        if (next != null && next != last) { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); last = next }
                        currentPreview(next)
                    }
                }
            } finally { currentPreview(null) }
        }
    }
}
