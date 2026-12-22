package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.data.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import java.time.*
import java.time.format.DateTimeFormatter

@Composable
fun SportsLoading(label: String = "Updating scores") {
    Row(Modifier.padding(horizontal = 20.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), color = Muted, strokeWidth = 1.5.dp)
        Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun GamePlaceholder() {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 20.dp), color = Panel, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Box(Modifier.width(80.dp).height(10.dp).clip(CircleShape).background(Muted.copy(alpha = .12f)))
            repeat(2) { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Muted.copy(alpha = .10f)))
                Box(Modifier.fillMaxWidth(.65f).height(14.dp).clip(CircleShape).background(Muted.copy(alpha = .10f)))
            } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SportsDateSheet(day: LocalDate, selectedLeagues: Set<League>, finalOnly: Boolean, dismiss: () -> Unit, select: (LocalDate) -> Unit,
    changeLeagues: (Set<League>) -> Unit,
    loadEvents: suspend (LocalDate) -> CalendarEvents = { calendarEvents(it) }) {
    val today = LocalDate.now()
    val start = today.minusDays(2)
    val end = today.plusDays(13)
    val firstMonth = YearMonth.from(start)
    val lastMonth = YearMonth.from(end)
    var month by remember { mutableStateOf(YearMonth.from(day.coerceIn(start, end))) }
    val allEvents by produceState<CalendarEvents?>(null, today) { value = loadEvents(today) }
    val events = allEvents?.forLeagues(effectiveLeagueSelection(selectedLeagues))
    val foreground = MaterialTheme.colorScheme.onSurface
    val firstWeekday = java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).firstDayOfWeek
    val first = month.atDay(1)
    val leading = (first.dayOfWeek.value - firstWeekday.value + 7) % 7
    val dates = (0L until 42L).map { first.minusDays(leading.toLong()).plusDays(it) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SecondaryButton(onClick = { month = YearMonth.from(today); select(today) }, shape = RoundedCornerShape(24.dp), modifier = Modifier.heightIn(min = 44.dp)) { Text("Today", color = foreground) }
                Text("Game calendar", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                SecondaryButton(onClick = dismiss, shape = RoundedCornerShape(24.dp), modifier = Modifier.heightIn(min = 44.dp)) { Text("Done", color = foreground) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = hapticClick { month = month.minusMonths(1) }, enabled = month > firstMonth) {
                        Icon(Icons.Rounded.ChevronLeft, "Previous month", Modifier.size(20.dp))
                    }
                    Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = hapticClick { month = month.plusMonths(1) }, enabled = month < lastMonth) {
                        Icon(Icons.Rounded.ChevronRight, "Next month", Modifier.size(20.dp))
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { index ->
                        val weekday = DayOfWeek.of((firstWeekday.value - 1 + index) % 7 + 1)
                        Text(weekday.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()), Modifier.weight(1f),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                }
                dates.chunked(7).forEach { week ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        week.forEach { date -> DateCell(date, day, today, end, Modifier.weight(1f), events, select) }
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = ((maxWidth + 10.dp) / 114.dp).toInt().coerceIn(2, 3)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    sportsLeagueDisplayOrder.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { league ->
                                val active = selectedLeagues.singleOrNull() == league
                                Surface(onClick = hapticClick { changeLeagues(toggleLeagueSelection(selectedLeagues, league)) },
                                    modifier = Modifier.weight(1f).heightIn(min = 44.dp).semantics {
                                        contentDescription = league.displayName; stateDescription = if (active) "Selected" else "Not selected"
                                    }, shape = RoundedCornerShape(12.dp), color = foreground.copy(alpha = if (active) .12f else .04f)) {
                                    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        LeagueLogo(league, Modifier.size(18.dp))
                                        Box(Modifier.size(5.dp).clip(CircleShape).background(leagueDotColor(league)))
                                        Text(league.displayName, style = MaterialTheme.typography.labelSmall, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (active) foreground else Muted)
                                        if (active) Icon(Icons.Rounded.Check, null, Modifier.size(10.dp))
                                    }
                                }
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
            Text("Choose one league for the schedule and calendar. Tap it again to show all leagues.", color = Muted, style = MaterialTheme.typography.labelSmall)
            if (events == null) SportsLoading("Finding recent results and upcoming games")
            else if (events.unavailable.isNotEmpty()) Text("Some event markers are unavailable. Select a day to check its schedule.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Text("Browse results from the past two days or games in the next two weeks. Dots show leagues with scheduled games.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DateCell(date: LocalDate, selected: LocalDate, today: LocalDate, end: LocalDate, modifier: Modifier,
    events: CalendarEvents?, select: (LocalDate) -> Unit) {
    val active = date == selected
    val enabled = date in today.minusDays(2)..end
    val leagues = sportsLeagueDisplayOrder.filter { it in events?.days?.get(date).orEmpty() }
    val description = date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d")) + ": " + when {
        !enabled -> "Outside available dates"
        events == null -> "Loading games"
        leagues.isNotEmpty() -> leagues.joinToString { it.displayName } + " games" + if (events.unavailable.isNotEmpty()) "; other leagues unavailable" else ""
        events.unavailable.isNotEmpty() -> "Schedule markers unavailable"
        else -> "No games scheduled"
    }
    val foreground = MaterialTheme.colorScheme.onSurface
    Surface(onClick = hapticClick { select(date) }, enabled = enabled, modifier = modifier.height(48.dp).semantics {
        contentDescription = description; stateDescription = if (active) "Selected" else "Not selected"
    }, shape = RoundedCornerShape(12.dp), color = if (active) foreground else Color.Transparent,
        contentColor = if (active) MaterialTheme.colorScheme.surface else foreground.copy(alpha = if (enabled) 1f else .25f),
        border = if (date == today && !active) BorderStroke(1.dp, Muted.copy(alpha = .4f)) else null) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.bodyMedium, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            Row(Modifier.height(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                if (enabled) leagues.forEach { league -> Box(Modifier.size(4.dp).clip(CircleShape).background(leagueDotColor(league))) }
            }
        }
    }
}

private fun leagueDotColor(league: League): Color = when (league) {
    League.NFL -> Color(0xFF399BF5)
    League.CFL -> Color(0xFFE15D68)
    League.NBA -> Color(0xFFEF883D)
    League.WNBA -> Color(0xFFDB65B5)
    League.NHL -> Color(0xFF46BDB3)
    League.MLB -> Color(0xFF9473E8)
    League.NCAAF -> Color(0xFF79A8D5)
    League.NCAAM -> Color(0xFFE8A44D)
    League.NCAAW -> Color(0xFFD881AE)
    League.TENNIS -> Color(0xFFB9D977)
}
