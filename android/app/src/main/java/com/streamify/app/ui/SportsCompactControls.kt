package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.data.League
import com.streamify.app.data.displayName
import com.streamify.app.data.sportsLeagueDisplayOrder
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@Composable
fun SportsScheduleHeading(scope: String, count: Int, status: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp).semantics { contentDescription = "Sports schedule heading" }, verticalAlignment = Alignment.CenterVertically) {
        Text(scope, Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Text("$count ${if (status == "Live") "live " else ""}${if (count == 1) "game" else "games"}", fontSize = 11.sp, color = Muted)
    }
}

/** One scope at a time. Followed teams intentionally spans all leagues. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SportsCompactToolbar(
    leagues: Set<League>, day: LocalDate, status: String, following: Boolean, loading: Boolean,
    multiWatchCount: Int, layout: String = "List", chooseScope: (League?, Boolean) -> Unit,
    chooseStatus: (String) -> Unit, chooseDate: () -> Unit, chooseLayout: (String) -> Unit,
    overview: () -> Unit, channels: () -> Unit, multiWatch: () -> Unit, refresh: () -> Unit,
    showTennisDoubles: Boolean = false, chooseTennisDoubles: (Boolean) -> Unit = {},
    statusCounts: Map<String, Int> = emptyMap()
) {
    var more by remember { mutableStateOf(false) }
    var displayOptions by remember { mutableStateOf(false) }
    val selected = leagues.singleOrNull()
    Column(Modifier.fillMaxWidth()) {
        LazyRow(Modifier.fillMaxWidth().excludeSportsDaySwipe(), contentPadding = PaddingValues(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item { ScopeItem("Followed\nteams", null, following, "Followed teams", true) { chooseScope(null, true) } }
            item { ScopeItem("All", null, selected == null && !following, "All leagues", false) { chooseScope(null, false) } }
            sportsLeagueDisplayOrder.forEach { league ->
                item { ScopeItem(league.displayName, league, selected == league && !following, "${league.displayName} league", false) { chooseScope(league, false) } }
            }
        }
        HorizontalDivider(thickness = .5.dp, color = Muted.copy(alpha = .13f))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).excludeSportsDaySwipe(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                listOf("Live", "Pregame", "Upcoming", "Final").forEach { option ->
                    val active = status == option
                    val title = option
                    val count = statusCounts[option] ?: 0
                    val labelColor = if (active) MaterialTheme.colorScheme.onSurface else Muted
                    Box(Modifier.width(IntrinsicSize.Max).height(44.dp).widthIn(min = 44.dp).excludeSportsDaySwipe()
                        .selectable(active, role = Role.Tab, onClick = hapticClick { chooseStatus(option) })
                        .semantics(mergeDescendants = true) {
                            contentDescription = "$option games"
                            stateDescription = "${statusCounts[option] ?: 0} games, ${if (active) "Selected" else "Not selected"}"
                        }, contentAlignment = Alignment.Center) {
                        Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(title, fontSize = 12.sp, maxLines = 1, color = labelColor,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
                                    if (count > 0) Box(Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp)
                                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .08f), RoundedCornerShape(5.dp))
                                        .padding(horizontal = 5.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
                                        Text(count.toString(), fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                            color = labelColor, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                            HorizontalDivider(thickness = 2.dp, color = if (active) MaterialTheme.colorScheme.onSurface else Color.Transparent)
                        }
                    }
                }
            }
            Surface(onClick = hapticClick(chooseDate), modifier = Modifier.height(44.dp).widthIn(min = 64.dp).excludeSportsDaySwipe().semantics {
                contentDescription = "Choose sports date"; stateDescription = day.toString()
            }, shape = RoundedCornerShape(10.dp), color = Color.Transparent) {
                Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Icon(Icons.Rounded.CalendarToday, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurface)
                    Text(if (day == LocalDate.now()) "Today" else day.format(DateTimeFormatter.ofPattern("MMM d")), fontSize = 12.sp, maxLines = 1)
                }
            }
            Box {
                IconButton(onClick = hapticClick { more = true }, modifier = Modifier.size(44.dp).excludeSportsDaySwipe()) { Icon(Icons.Rounded.MoreHoriz, "More sports options", Modifier.size(18.dp)) }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem(text = { Text("Today’s live games") }, onClick = hapticClick { more = false; chooseScope(null, false); chooseStatus("Live") }, leadingIcon = { Icon(Icons.Rounded.Sports, null) })
                    DropdownMenuItem(text = { Text("Browse by league") }, onClick = hapticClick { more = false; overview() }, leadingIcon = { Icon(Icons.Rounded.Sports, null) })
                    DropdownMenuItem(text = { Text("Sports channels") }, onClick = hapticClick { more = false; channels() }, leadingIcon = { Icon(Icons.Rounded.LiveTv, null) })
                    DropdownMenuItem(text = { Text("Multi-watch · $multiWatchCount/4") }, onClick = hapticClick { more = false; multiWatch() }, leadingIcon = { Icon(Icons.Rounded.GridView, null) })
                    DropdownMenuItem(text = { Text("Display options") }, onClick = hapticClick { more = false; displayOptions = true }, leadingIcon = { Icon(Icons.Rounded.Tune, null) })
                    HorizontalDivider(color = Muted.copy(alpha = .12f))
                    DropdownMenuItem(text = { Text("Refresh scores") }, enabled = !loading, onClick = hapticClick { more = false; refresh() }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                }
            }
        }
        HorizontalDivider(thickness = .5.dp, color = Muted.copy(alpha = .13f))
    }
    if (displayOptions) ModalBottomSheet(onDismissRequest = { displayOptions = false }, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Display options", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = hapticClick { displayOptions = false }) { Text("Done", color = MaterialTheme.colorScheme.onSurface) }
            }
            listOf("List", "Slider").forEach { option ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(layout == option, role = Role.RadioButton,
                    onClick = hapticClick { chooseLayout(option) }), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(if (option == "List") Icons.Rounded.ViewList else Icons.Rounded.ViewCarousel, null, Modifier.size(20.dp))
                    Text(option, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    if (layout == option) Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                }
            }
            if (selected == League.TENNIS) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Show doubles", Modifier.weight(1f))
                Switch(checked = showTennisDoubles, onCheckedChange = chooseTennisDoubles,
                    modifier = Modifier.semantics { contentDescription = "Show doubles" })
            }
        }
    }
}

@Composable
private fun ScopeItem(title: String, league: League?, selected: Boolean, description: String, followed: Boolean, choose: () -> Unit) {
    Column(Modifier.width(if (followed) 62.dp else 46.dp).height(73.dp).selectable(selected, role = Role.Tab, onClick = hapticClick(choose))
        .semantics { contentDescription = description; stateDescription = if (selected) "Selected" else "Not selected" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(34.dp), contentAlignment = Alignment.Center) {
            if (league != null) LeagueLogo(league, Modifier.size(27.dp).padding(2.dp))
            else Icon(if (followed) { if (selected) Icons.Rounded.Star else Icons.Outlined.StarBorder } else { if (selected) Icons.Rounded.GridView else Icons.Outlined.GridView }, null,
                Modifier.size(21.dp), tint = if (followed && selected) Color(0xFFF2C94C) else if (selected) MaterialTheme.colorScheme.onSurface else Muted)
        }
        Text(title, Modifier.height(28.dp), fontSize = 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Center, maxLines = 2, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, color = if (selected) MaterialTheme.colorScheme.onSurface else Muted)
        Spacer(Modifier.weight(1f))
        if (selected) HorizontalDivider(Modifier.fillMaxWidth(), thickness = 2.dp, color = MaterialTheme.colorScheme.onSurface)
    }
}
