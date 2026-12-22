package com.streamify.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.streamify.app.Destination
import com.streamify.app.PlayerActivity
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import com.streamify.app.player.rememberSportsWatchSource

@Composable
fun GameCard(
    game: Game, vm: StreamifyViewModel? = null, beforeTeamNavigate: () -> Unit = {},
    onTeam: ((Team) -> Unit)? = null, isFollowing: (Team) -> Boolean = { false },
    toggleFollow: ((Team) -> Unit)? = null, onWatch: (() -> Unit)? = null, select: () -> Unit
) {
    if (game.league == League.TENNIS) { TennisGameCard(game, vm, onWatch, select = select); return }
    val context = LocalContext.current
    val canWatch = rememberSportsCanWatch(game)
    val watchSource = rememberSportsWatchSource(game.key)
    val winner = game.finalWinner()
    val teamAction: ((Team) -> Unit)? = if (vm != null) { team -> beforeTeamNavigate(); vm.navigate(Destination.TeamDetail(game.league, team)) } else onTeam
    val followAction: ((Team) -> Unit)? = if (vm != null) { team -> vm.toggleTeam(game.league, team) } else toggleFollow
    val baseball = game.baseball?.takeIf { game.live && game.league == League.MLB }
    val hockey = game.live && game.league == League.NHL && game.hockeySummary != null
    val footerContext: (@Composable () -> Unit)? = when {
        baseball != null -> { { BaseballSituationScorebug(baseball) } }
        hockey -> { { SportsLiveSituationStrip(game) } }
        else -> null
    }
    SportsSpotlightCard(game, Modifier.fillMaxWidth().padding(horizontal = 12.dp).then(watchSource.modifier), select) {
        Column {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).excludeSportsDaySwipe().clip(RoundedCornerShape(8.dp)).clickable(onClick = hapticClick(select))
                    .semantics(mergeDescendants = true) { contentDescription = "${game.league.name}, ${game.away.name} vs ${game.home.name}, Game Center" }, verticalAlignment = Alignment.CenterVertically) {
                    LeagueLogo(game.league, Modifier.size(20.dp).padding(2.dp))
                    Text(game.round.ifBlank { game.league.displayName }, Modifier.padding(start = 7.dp), color = Muted,
                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Text(if (game.state == "pre") gameTime(game) else if (game.state == "post") "FINAL" else game.status,
                        color = if (game.live) MaterialTheme.colorScheme.onSurface else Muted, fontSize = 11.sp, maxLines = 1)
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(game.away, game.home).forEach { team ->
                        CompactTeamRow(game, team, winner?.id == team.id, winner != null && winner.id != team.id,
                            vm?.isFollowing(game.league, team) ?: isFollowing(team), teamAction, followAction, select)
                    }
                }
                if (footerContext == null) SportsLiveSituationStrip(game)
            }
            if (footerContext != null || game.state != "post" || canWatch) {
                Column(Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = .012f))) {
                    HorizontalDivider(thickness = .5.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = .07f))
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        SportsCardFooter(footerContext) {
                            if (game.state != "post") TrackGameButton(game)
                            if (canWatch) Surface(onClick = hapticClick { watchSource.open { onWatch?.invoke() ?: context.startActivity(PlayerActivity.gameIntent(context, game)) } },
                                modifier = Modifier.height(36.dp).excludeSportsDaySwipe().semantics { contentDescription = "Watch ${game.away.abbreviation} vs ${game.home.abbreviation}" },
                                shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("Watch", fontSize = 12.sp, fontWeight = FontWeight.SemiBold); Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keep the live situation beside the buttons, wrapping above them on narrow cards or large text. */
@Composable
private fun SportsCardFooter(context: (@Composable () -> Unit)?, actions: @Composable RowScope.() -> Unit) {
    if (context == null) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Spacer(Modifier.weight(1f)); actions()
        }
    } else SubcomposeLayout(Modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val contextView = subcompose("context", context).single().measure(loose)
        val actionView = subcompose("actions") {
            Row(Modifier.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        }.single().measure(loose)
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else contextView.width + 12.dp.roundToPx() + actionView.width
        val inline = contextView.width + 12.dp.roundToPx() + actionView.width <= width
        val height = constraints.constrainHeight(if (inline) maxOf(contextView.height, actionView.height) else contextView.height + 6.dp.roundToPx() + actionView.height)
        layout(width, height) {
            contextView.placeRelative(0, if (inline) (height - contextView.height) / 2 else 0)
            actionView.placeRelative((width - actionView.width).coerceAtLeast(0), if (inline) (height - actionView.height) / 2 else height - actionView.height)
        }
    }
}

/** The row is the sole tap/hold owner; neither opponent nor card lifts with it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactTeamRow(game: Game, team: Team, winner: Boolean, loser: Boolean, following: Boolean,
    openTeam: ((Team) -> Unit)?, follow: ((Team) -> Unit)?,select:()->Unit) {
    var actions by remember(game.key, team.id) { mutableStateOf(false) }
    val interaction = remember(game.key, team.id) { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val raised = pressed || actions
    val scale by animateFloatAsState(if (raised) 1.012f else 1f, label = "Team press")
    val haptics = LocalHapticFeedback.current
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.fillMaxWidth().zIndex(if (raised) 1f else 0f)) {
        Surface(Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(if (raised) 8.dp else 0.dp, shape).clip(shape).excludeSportsDaySwipe()
            .combinedClickable(role = Role.Button,
                interactionSource = interaction, indication = LocalIndication.current,
                onClick = hapticClick(select), onLongClickLabel = "${team.name} actions",
                onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); actions = true })
            .semantics(mergeDescendants = true) { contentDescription = if (actions) team.name else "${team.name}, ${team.score.ifBlank { "no" }} points"; stateDescription = if (following) "Following" else "Not followed" },
            shape = shape, color = if (raised) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent) {
            Row(Modifier.heightIn(min = 56.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                RemoteImage(team.logo, null, Modifier.size(36.dp), ContentScale.Fit, transparentBackground = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(team.rankedName(), maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, color = if (loser && !actions) Muted else MaterialTheme.colorScheme.onSurface)
                    if (!actions && team.record.isNotBlank()) Text(team.record, fontSize = 10.sp, color = Muted)
                }
                if (!actions) {
                    if (game.possessionTeam?.id == team.id) Icon(if (game.league.sport == "football") Icons.Rounded.SportsFootball else Icons.Rounded.SportsBasketball,
                        "${team.name} possession", Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Text(if (game.state == "pre") "—" else team.score.ifBlank { "—" }, fontSize = 28.sp, fontWeight = if (loser) FontWeight.Medium else FontWeight.SemiBold, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"), color = if (loser) Muted else MaterialTheme.colorScheme.onSurface)
                    if (winner) Icon(Icons.Rounded.ChevronLeft, "${team.name} won", Modifier.size(10.dp), tint = Muted)
                    else Spacer(Modifier.width(10.dp))
                }
            }
        }
        DropdownMenu(expanded = actions, onDismissRequest = { actions = false }) {
            if (follow != null) DropdownMenuItem(text = { Text("${if (following) "Unfollow" else "Follow"} ${team.name}") },
                leadingIcon = { Icon(if (following) Icons.Rounded.Star else Icons.Rounded.StarBorder, null, tint = if (following) Color(0xFFF2C94C) else MaterialTheme.colorScheme.onSurface) },
                onClick = hapticClick { actions = false; follow(team) })
            if (openTeam != null) DropdownMenuItem(text = { Text("View ${team.name}") }, leadingIcon = { Icon(Icons.Rounded.People, null) },
                onClick = hapticClick { actions = false; openTeam(team) })
        }
    }
}
