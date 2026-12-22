package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.app.data.*

@Composable
internal fun GamePlayByPlay(game: Game, periods: List<GamePlayPeriod>) {
    var selected by remember(game.key) { mutableStateOf<Int?>(null) }
    var expanded by remember(game.key) { mutableStateOf(setOf(periods.firstOrNull()?.number)) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("game-play-by-play"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        if (periods.isEmpty()) Message("Play-by-play unavailable","The game feed has not supplied a play log.")
        else {
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilterPill("All",selected==null,{selected=null})
                periods.forEach { period -> FilterPill(game.league.periodTitle(period.number),selected==period.number,{
                    selected=period.number;expanded=expanded+period.number
                }) }
            }
            periods.filter { selected==null || selected==it.number }.forEach { period ->
                Surface(shape=RoundedCornerShape(12.dp),color=Panel,modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal=12.dp)) {
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(onClick=hapticClick {
                            expanded=if(period.number in expanded)expanded-period.number else expanded+period.number
                        }).testTag("game-play-group-${period.number}"),verticalAlignment=Alignment.CenterVertically) {
                            Text(game.league.periodTitle(period.number),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                            Text("${period.plays.size} plays",color=Muted,style=MaterialTheme.typography.labelSmall)
                            Icon(if(period.number in expanded)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,null,Modifier.padding(start=8.dp).size(18.dp),tint=Muted)
                        }
                        if(period.number in expanded)period.plays.forEachIndexed { index,play ->
                            if(index>0)HorizontalDivider(color=Muted.copy(alpha=.12f))
                            Row(Modifier.padding(vertical=12.dp).testTag("game-play-${play.id}"),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                Text(play.clock.ifBlank { "—" },Modifier.width(42.dp),color=Muted,style=MaterialTheme.typography.labelMedium)
                                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Text(play.text,style=MaterialTheme.typography.bodyMedium,fontWeight=if(play.scoring)FontWeight.SemiBold else FontWeight.Normal)
                                    if(play.awayScore.isNotBlank()&&play.homeScore.isNotBlank())Text("${game.away.abbreviation} ${play.awayScore} · ${game.home.abbreviation} ${play.homeScore}",color=Muted,style=MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GamePlayers(game: Game, groups: List<PlayerStatGroup>) {
    var selectedTeam by remember(game.key) { mutableStateOf(game.away.id) }
    var category by remember(game.key,selectedTeam) { mutableStateOf<String?>(null) }
    val teamGroups=groups.filter { it.teamId==selectedTeam }
    val active=teamGroups.firstOrNull { it.id==category }?:teamGroups.firstOrNull()
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp).testTag("game-player-stats"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(game.away,game.home).forEach { team ->
                Surface(onClick=hapticClick {selectedTeam=team.id},modifier=Modifier.weight(1f).testTag("game-players-team-${team.id}").semantics(mergeDescendants=true) {selected=selectedTeam==team.id;contentDescription="${team.name} players"},shape=RoundedCornerShape(10.dp),
                    color=if(selectedTeam==team.id)MaterialTheme.colorScheme.onSurface else Panel,
                    contentColor=if(selectedTeam==team.id)MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface) {
                    Row(Modifier.fillMaxWidth().heightIn(min=44.dp).padding(horizontal=12.dp),horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
                        RemoteImage(team.logo,"${team.name} logo",Modifier.size(28.dp),ContentScale.Fit,transparentBackground=true)
                    }
                }
            }
        }
        if(teamGroups.size>1)Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            teamGroups.forEach {group->FilterPill(group.title.ifBlank {"Stats"},group.id==active?.id,{category=group.id})}
        }
        if(active==null)Message("Player stats unavailable","Individual stats will appear when the game feed provides them.")
        else key(active.id) {PlayerGameTable(active)}
    }
}

@Composable
private fun PlayerGameTable(group: PlayerStatGroup) {
    val scale=LocalDensity.current.fontScale
    val foreground=MaterialTheme.colorScheme.onSurface
    val rowHeight=(56*scale).dp
    val headerHeight=34.dp
    Surface(shape=RoundedCornerShape(12.dp),color=Panel,modifier=Modifier.fillMaxWidth(),border=BorderStroke(.5.dp,foreground.copy(alpha=.12f))) {
        Row(Modifier.clip(RoundedCornerShape(12.dp))) {
            Column(Modifier.width(minOf(210.dp,(154*scale).dp))) {
                Box(Modifier.fillMaxWidth().height(headerHeight).padding(start=10.dp),contentAlignment=Alignment.CenterStart) {
                    Text("PLAYER",style=MaterialTheme.typography.labelSmall,color=Muted)
                }
                group.players.forEachIndexed {index,player->
                    Row(Modifier.fillMaxWidth().height(rowHeight).background(if(index%2==1)foreground.copy(alpha=.025f) else Color.Transparent)
                        .padding(horizontal=8.dp).testTag("game-player-${player.id}"),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        Surface(shape=CircleShape,color=MaterialTheme.colorScheme.onSurface.copy(alpha=.05f)) {
                            RemoteImage(player.photo,null,Modifier.size(28.dp),ContentScale.Fit,Icons.Rounded.Person)
                        }
                        Column(Modifier.weight(1f)) {
                            Text(player.name,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(if(player.didNotPlay)"DNP" else listOf(player.position,player.number.takeIf {it.isNotBlank()}?.let {"#$it"}).filterNotNull().filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.labelSmall,color=Muted)
                        }
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f)) {
                val width=maxOf((48*scale).dp,maxWidth/maxOf(1,group.labels.size))
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    group.labels.forEachIndexed {column,label->
                        Column(Modifier.width(width)) {
                            Box(Modifier.height(headerHeight).fillMaxWidth().semantics {contentDescription=group.descriptions.getOrNull(column)?:label},contentAlignment=Alignment.Center){Text(label,style=MaterialTheme.typography.labelSmall,color=Muted,maxLines=1)}
                            group.players.forEachIndexed {index,player->
                                Box(Modifier.height(rowHeight).fillMaxWidth().background(if(index%2==1)foreground.copy(alpha=.025f) else Color.Transparent)
                                    .testTag("game-player-${player.id}-stat-$column").semantics {contentDescription="${player.name}, $label"},contentAlignment=Alignment.Center) {
                                    Text(player.values.getOrNull(column)?:"—",style=MaterialTheme.typography.bodySmall,fontWeight=FontWeight.Medium,maxLines=1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
