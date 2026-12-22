package com.streamify.app.ui

import android.animation.ValueAnimator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.streamify.app.PlayerActivity
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun MoviePickShortcut(vm: StreamifyViewModel) {
    key(vm.profileState.context) {
        var showing by remember { mutableStateOf(false) }
        Card(onClick = hapticClick { showing = true }, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("home-pick-for-me")) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Shuffle, null, Modifier.size(28.dp), tint = Muted)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text("Pick for me", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Choose a genre. Find your next movie.", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(22.dp))
            }
        }
        if (showing) MoviePickSheet(vm, { showing = false }) { showing = false; vm.selected = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoviePickSheet(vm: StreamifyViewModel, dismiss: () -> Unit, open: (Media) -> Unit) {
    val context = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var genre by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var pool by remember { mutableStateOf<MoviePickPool?>(null) }
    var picked by remember { mutableStateOf<Media?>(null) }
    var shown by remember { mutableStateOf(emptySet<String>()) }
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    LaunchedEffect(request) {
        val chosen = genre
        if (request > 0 && chosen != null) {
            loading = true; error = null
            try {
                val candidates = pool ?: vm.repository.moviePickPool(chosen.first, vm.history).also { pool = it }
                val choice = MoviePickPolicy.choose(candidates.items, vm.history, candidates.recommended, shown)
                if (choice == null) error = "You’ve seen this batch. Choose another genre for more movies."
                else { shown = shown + choice.key; picked = choice }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = "Couldn’t find a movie just now. ${failure.message.orEmpty()}" }
            finally { loading = false }
        }
    }
    // Height is a function of the window only. Loading keeps the current pick.
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, containerColor = Canvas, modifier = Modifier.fillMaxHeight(.94f)) {
        BoxWithConstraints(Modifier.fillMaxSize().testTag("movie-pick-viewport")) {
            val wide = maxWidth >= 600.dp
            val artHeight = (maxHeight * .38f).coerceIn(180.dp, 360.dp)
            val movie = picked
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth().testTag("movie-pick-content")) {
                    if (movie == null) Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().fillMaxHeight().align(Alignment.TopCenter).verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = 76.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("What are you in the mood for?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Movies from 2000 onward, with a little inspiration from your watch history. Already watched titles stay out.", color = Muted, style = MaterialTheme.typography.bodyMedium)
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val columns = ((maxWidth.value + 10) / 145).toInt().coerceIn(2, 4)
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                MoviePickPolicy.genres.chunked(columns).forEach { row ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        row.forEach { item ->
                                            val selected = genre == item
                                            Surface(onClick = hapticClick { genre = item; pool = null; shown = emptySet(); error = null }, enabled = !loading,
                                                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("movie-pick-genre-${item.first}").semantics { this.selected = selected },
                                                shape = RoundedCornerShape(12.dp), color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), contentColor = if (selected) Canvas else MaterialTheme.colorScheme.onSurface) {
                                                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    Text(item.second, Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                                                    if (selected) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    } else Crossfade(movie, Modifier.fillMaxSize(), animationSpec = tween(if (ValueAnimator.areAnimatorsEnabled()) 180 else 0), label = "Movie pick crossfade") { media ->
                        Column(Modifier.fillMaxSize().verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
                            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                                Box(Modifier.fillMaxWidth().height(artHeight)) {
                                    RemoteImage(media.image(wide = true), null, Modifier.fillMaxSize(), scale = ContentScale.Crop, fallbackUrl = media.image())
                                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .12f), .35f to Color.Transparent, 1f to Canvas)))
                                }
                                Column(Modifier.offset(y = (-24).dp).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(genre?.second.orEmpty().uppercase(), color = Muted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.height(18.dp))
                                    Text(media.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("movie-pick-result"))
                                    Text("${media.year} · ★ ${"%.1f".format(media.rating)}", color = Muted, style = MaterialTheme.typography.bodyMedium)
                                    Text(media.overview.ifBlank { "Explore this movie for more details." }, color = Muted, minLines = 3, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("movie-pick-synopsis"))
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().background(Canvas), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp).testTag("movie-pick-actions"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth().height(36.dp).testTag("movie-pick-status"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (loading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Muted)
                            Text(if (loading) "Finding your movie…" else error ?: " ", color = Muted, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (movie == null) Button(onClick = hapticClick { request++ }, enabled = genre != null && !loading, shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface, contentColor = Canvas), modifier = Modifier.fillMaxWidth().height(50.dp).testTag("movie-pick-draw")) {
                            Icon(Icons.Rounded.Shuffle, null); Spacer(Modifier.width(8.dp)); Text("Pick for me")
                        } else {
                            val another: @Composable (Modifier) -> Unit = { modifier -> SecondaryButton(onClick = { request++ }, enabled = !loading, modifier = modifier.testTag("movie-pick-another")) { Icon(Icons.Rounded.Shuffle, null); Spacer(Modifier.width(8.dp)); Text("Pick another") } }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = hapticClick { scope.launch {
                                    sheet.hide(); vm.record(movie, 1, 1)
                                    val server = vm.store.servers.firstOrNull { it.id == vm.store.serverId } ?: vm.store.servers.first()
                                    context.startActivity(PlayerActivity.mediaIntent(context, movie, 1, 1, server.id)); dismiss()
                                } }, shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface, contentColor = Canvas), modifier = Modifier.weight(1f).height(50.dp).testTag("movie-pick-watch")) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Watch") }
                                val saved = vm.saved.any { it.key == movie.key }
                                SecondaryButton(onClick = { vm.toggleSaved(movie) }, modifier = Modifier.width(48.dp).height(50.dp).testTag("movie-pick-save"), contentPadding = PaddingValues(0.dp)) {
                                    Icon(if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, if (saved) "Saved for later" else "Save for later", Modifier.size(22.dp))
                                }
                                if (wide) another(Modifier.weight(1f).height(50.dp))
                            }
                            if (!wide) another(Modifier.fillMaxWidth().height(48.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TextButton(onClick = hapticClick { scope.launch { sheet.hide(); open(movie) } }, modifier = Modifier.weight(1f).height(44.dp).testTag("movie-pick-open"), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) { Text("View movie") }
                                TextButton(onClick = hapticClick { request = 0; picked = null; loading = false; error = null }, modifier = Modifier.weight(1f).height(44.dp).testTag("movie-pick-change"), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) { Text("Change genre") }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(60.dp).background(Brush.verticalGradient(if (movie == null) listOf(Canvas, Canvas) else listOf(Color.Black.copy(alpha = .55f), Color.Transparent))).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Pick for me", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = if (movie == null) MaterialTheme.colorScheme.onSurface else Color.White)
                IconButton(onClick = hapticClick(dismiss), modifier = Modifier.size(40.dp).background(if (movie == null) MaterialTheme.colorScheme.onSurface.copy(alpha = .06f) else Color.Black.copy(alpha = .35f), CircleShape)) { Icon(Icons.Rounded.Close, "Done", Modifier.size(20.dp), tint = if (movie == null) MaterialTheme.colorScheme.onSurface else Color.White) }
            }
        }
    }
}
