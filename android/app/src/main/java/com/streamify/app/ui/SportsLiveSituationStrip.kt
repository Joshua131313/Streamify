package com.streamify.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.data.*
import kotlin.math.roundToInt

@Composable
fun SportsLiveSituationStrip(game: Game) {
    if (!game.live && game.league.sport != "football") return
    if(game.league==League.NHL && game.hockeySummary!=null) {
        HockeySituationTag(game)
        return
    }
    val situation = game.liveSituation.takeIf { game.live }
    if (game.league.sport == "football") {
        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (!situation?.downDistance.isNullOrBlank() || !situation?.fieldPosition.isNullOrBlank()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(situation?.downDistance.orEmpty(), fontSize = 10.sp, color = Muted, fontWeight = FontWeight.Medium)
                if (!situation?.downDistance.isNullOrBlank() && !situation?.fieldPosition.isNullOrBlank()) Text("·", fontSize = 10.sp, color = Muted)
                Text(situation?.fieldPosition.orEmpty(), fontSize = 10.sp, color = Muted)
                Spacer(Modifier.weight(1f))
            }
            run {
                val field = game.footballFieldPosition
                val fieldYards = game.league.footballFieldYards(game.date)
                val yardMarks = (0..fieldYards step 10).toSet().plus(fieldYards / 2).sorted()
                val primary = sportsTeamColor(game.possessionTeam, Color(0xFF52636A))
                val fieldForeground = MaterialTheme.colorScheme.onSurface
                val track = fieldForeground.copy(alpha = .08f)
                Column(Modifier.semantics(mergeDescendants = true) { contentDescription = field?.let { "Football field: ${(it.progress * fieldYards).roundToInt()} yards from ${game.possessionTeam?.name}'s goal, advancing ${if (it.advancesRight) "right" else "left"}" } ?: "Football field: position unavailable" }) {
                    Canvas(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(3.dp))) {
                        drawRect(track)
                        if (field != null) {
                            drawRect(primary, topLeft = Offset((field.fillStart * size.width).toFloat(), 0f),
                                size = Size((field.progress * size.width).toFloat(), size.height))
                        }
                        for (yard in yardMarks) {
                            val ratio = yard.toDouble() / fieldYards
                            val x = (size.width * ratio).toFloat()
                            val inset = if (yard == fieldYards / 2) 1.dp.toPx() else 3.dp.toPx()
                            val inPossessionFill = field?.let { if (it.advancesRight) ratio <= it.ballPosition else ratio >= it.ballPosition } ?: false
                            val yardColor = if (inPossessionFill) Color.White else fieldForeground
                            drawLine(yardColor.copy(alpha = .7f), Offset(x, inset), Offset(x, size.height - inset), 1.dp.toPx())
                        }
                        if (field != null) {
                            val position = (field.ballPosition * size.width).toFloat()
                            drawLine(Color.White, Offset(position, 0f), Offset(position, size.height), 2.dp.toPx())
                            val arrowLeft = (position + if (field.advancesRight) -16.dp.toPx() else 4.dp.toPx())
                                .coerceIn(2.dp.toPx(), (size.width - 14.dp.toPx()).coerceAtLeast(2.dp.toPx()))
                            val arrowStart = arrowLeft + if (field.advancesRight) 0f else 10.dp.toPx()
                            val arrowEnd = arrowLeft + if (field.advancesRight) 10.dp.toPx() else 0f
                            val arrowBack = arrowEnd + if (field.advancesRight) -3.dp.toPx() else 3.dp.toPx()
                            val center = size.height / 2
                            val arrow = Path().apply {
                                moveTo(arrowStart, center); lineTo(arrowEnd, center)
                                moveTo(arrowBack, center - 3.dp.toPx())
                                lineTo(arrowEnd, center); lineTo(arrowBack, center + 3.dp.toPx())
                            }
                            drawPath(arrow, Color.Black.copy(alpha = .65f), style = Stroke(3.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                            drawPath(arrow, Color.White, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        ((0..fieldYards / 2 step 10).toList().let { it + listOf(fieldYards / 2) }.distinct()).let { marks ->
                            (marks + marks.dropLast(1).asReversed()).forEach { Text(it.toString(), fontSize = 7.sp, color = Muted) }
                        }
                    }
                }
            }
        }
    } else if (game.league == League.MLB) {
        game.baseball?.let { BaseballSituationScorebug(it) }
    } else if (game.league.sport == "basketball") {
        game.possessionTeam?.let { Text("${it.abbreviation} possession", Modifier.padding(horizontal = 6.dp, vertical = 4.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface) }
    }
}

@Composable
internal fun BaseballSituationScorebug(live: BaseballLive) {
    val dark = MaterialTheme.colorScheme.onSurface.luminance() > .5f
    val balls = if (dark) Color(0xFF66D496) else Color(0xFF16815B)
    val red = if (dark) Color(0xFFE7777B) else Color(0xFFC74755)
    Row(Modifier.height(36.dp).semantics { contentDescription = "Baseball situation" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        if (live.hasBaseData) BaseballFieldDiamond(live)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BaseballCountDots("balls", live.balls, balls, maximum = 4)
            BaseballCountDots("strikes", live.strikes, red, maximum = 3)
            BaseballCountDots("outs", live.outs, red, maximum = 2, fixedSlots = true)
        }
    }
}

@Composable
private fun BaseballCountDots(name: String, count: Int?, color: Color, maximum: Int, fixedSlots: Boolean = false) {
    val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = if (count == null) .25f else .55f)
    val filled = (count ?: 0).coerceIn(0, maximum)
    Row(Modifier.height(7.dp).widthIn(min = 29.dp).semantics(mergeDescendants = true) {
        contentDescription = count?.let { "$it ${if (it == 1) name.removeSuffix("s") else name}" } ?: "$name count unavailable"
    }, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(if (fixedSlots) maximum else filled) { index ->
            Canvas(Modifier.size(7.dp)) {
                val occupied = count != null && index < filled
                drawCircle(if (occupied) color else outline, radius = size.minDimension / 2 - if (occupied) 0f else .6.dp.toPx(),
                    style = if (occupied) Fill else Stroke(1.2.dp.toPx()))
            }
        }
    }
}

@Composable
private fun HockeySituationTag(game: Game) {
    val hockey = game.liveSituation?.hockey ?: return
    var expanded by remember(game.key) { mutableStateOf(false) }
    val ink = MaterialTheme.colorScheme.onSurface
    Column(if (expanded) Modifier.fillMaxWidth() else Modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
        Surface(onClick = hapticClick { expanded = !expanded }, shape = RoundedCornerShape(9.dp),
            color = ink.copy(alpha = .055f), border = BorderStroke(.7.dp, ink.copy(alpha = .10f)),
            modifier = Modifier.heightIn(min = 34.dp).excludeSportsDaySwipe().semantics {
                contentDescription = game.hockeySummary.orEmpty()
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }) {
            Row(Modifier.heightIn(min = 34.dp).padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(game.hockeySummary.orEmpty(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(13.dp))
            }
        }
        }
        if (expanded) Surface(shape = RoundedCornerShape(12.dp), color = ink.copy(alpha = .035f),
            border = BorderStroke(.5.dp, ink.copy(alpha = .08f))) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf(game.away, game.home).forEach { team -> Row(Modifier.fillMaxWidth()) {
                    Text(team.abbreviation, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Text("${if (team.id == game.away.id) hockey.awaySkaters else hockey.homeSkaters} skaters${if (team.id in hockey.emptyNetTeamIds) " · Empty net" else ""}", fontSize = 12.sp)
                } }
                hockey.strengthTime?.let { Row {
                    Text("Strength timer", Modifier.weight(1f), color = Muted, fontSize = 12.sp)
                    Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                } }
                Text("Feed snapshot · ${game.status}", fontSize = 11.sp, color = Muted)
            }
        }
    }
}

private fun sportsTeamColor(team: Team?, fallback: Color): Color =
    team?.primaryColorHex?.removePrefix("#")?.takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.toLongOrNull(16)?.let { Color((0xFF000000L or it).toInt()) } ?: fallback

@Composable
private fun BaseballFieldDiamond(live: BaseballLive) {
    val foreground = MaterialTheme.colorScheme.onSurface
    val dark = foreground.luminance() > .5f
    val occupiedColor = if (dark) Color.White else foreground
    Box(Modifier.size(46.dp, 34.dp).semantics { contentDescription = "Baseball diamond" }) {
        listOf(Triple("First", 28.dp to 15.dp, live.first), Triple("Second", 14.dp to 1.dp, live.second), Triple("Third", 0.dp to 15.dp, live.third)).forEach { (name, position, occupied) ->
            Canvas(Modifier.offset(position.first, position.second).size(18.dp).semantics {
                contentDescription = "$name base"; stateDescription = when (occupied) { true -> "Occupied"; false -> "Empty"; null -> "Unknown" }
            }) {
                rotate(45f) {
                    val bag = Size(12.5.dp.toPx(), 12.5.dp.toPx())
                    val origin = Offset((size.width - bag.width) / 2, (size.height - bag.height) / 2)
                    val corners = CornerRadius(.9.dp.toPx())
                    if (occupied == true) drawRoundRect(occupiedColor, origin, bag, corners)
                    else {
                        val inset = .55.dp.toPx()
                        drawRoundRect(foreground.copy(alpha = if (occupied == null) .25f else .45f),
                            origin + Offset(inset, inset), Size(bag.width - inset * 2, bag.height - inset * 2), corners,
                            style = Stroke(1.1.dp.toPx(), pathEffect = if (occupied == null)
                                PathEffect.dashPathEffect(floatArrayOf(1.2.dp.toPx(), 1.2.dp.toPx())) else null))
                    }
                }
            }
        }
    }
}
