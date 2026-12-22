package com.streamify.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.streamify.app.LoadState
import com.streamify.app.Destination
import com.streamify.app.PlayerActivity
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(media: Media, vm: StreamifyViewModel, active: Boolean = true, back: () -> Unit) {
    val context = LocalContext.current
    var castID by remember(media.key) { mutableStateOf<Int?>(null) }
    castID?.let { id ->
        ModalBottomSheet(onDismissRequest = { castID = null }, containerColor = Canvas,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
                PersonScreen(id, vm, onClose = { castID = null }, onMediaSelected = { castID = null; vm.selected = it })
            }
        }
    }
    var retry by remember { mutableIntStateOf(0) }
    val state by produceState(LoadState<Details>(loading = true), media.key, retry, vm.settingsRevision) {
        value = LoadState(loading = true)
        try { value = LoadState(vm.repository.details(media)) }
        catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(error = error.localizedMessage) }
    }
    val previous = vm.history.firstOrNull { it.media.key == media.key }
    var season by rememberSaveable(media.key) { mutableIntStateOf(previous?.season ?: 1) }
    var episodeRetry by remember { mutableIntStateOf(0) }
    val details = state.data
    val title = details?.media ?: media
    val releaseNotice = title.upcomingReleaseLabel(fallback = media)
    val canPlay = releaseNotice == null
    val episodes by produceState(LoadState<List<Episode>>(), media.key, season, episodeRetry, vm.catalogRevision, canPlay) {
        if (media.type != MediaType.MOVIE && canPlay) {
            value = LoadState(loading = true)
            try { value = LoadState(vm.repository.episodes(media.id, season, media.type)) }
            catch (error: Exception) { coroutineContext.ensureActive(); value = LoadState(error = error.localizedMessage) }
        } else value = LoadState()
    }
    val officialTrailer = if (title.type == MediaType.MOVIE && title.id == 940009)
        "https://www.netflix.com/tudum/articles/ray-gunn-trailer" else null
    val previewTrailer = if (officialTrailer != null) "https://www.youtube.com/watch?v=VL-xjzQFWsY" else details?.trailer
    val saved = vm.saved.any { it.key == media.key }
    val fontScale = LocalDensity.current.fontScale
    val titleInHero = fontScale < 1.5f
    var overviewExpanded by rememberSaveable(media.key) { mutableStateOf(false) }
    var overviewClipped by remember(media.key) { mutableStateOf(false) }
    val preferredSeason = previous?.season ?: season
    val preferredEpisode = previous?.episode ?: 1

    fun episodeReleaseNotice(selectedSeason: Int, number: Int): String? =
        if (selectedSeason != season) null else episodes.data?.firstOrNull { it.number == number }?.let { upcomingDateLabel(it.date) }

    fun play(number: Int = 1, selectedSeason: Int = season) {
        if (!canPlay || episodeReleaseNotice(selectedSeason, number) != null) return
        vm.record(title, selectedSeason, number)
        val server = vm.store.servers.firstOrNull { it.id == vm.store.serverId } ?: vm.store.servers.first()
        context.startActivity(PlayerActivity.mediaIntent(context, title, selectedSeason, number, server.id))
    }
    val list = rememberLazyListState()
    val previewVisible by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 0 }?.let { (it.offset + it.size).coerceAtMost(list.layoutInfo.viewportEndOffset) - it.offset.coerceAtLeast(list.layoutInfo.viewportStartOffset) > it.size / 2 } == true } }
    MediaDetailCard(media, list, back, active) { detailModifier, close, moving ->
    LazyColumn(state = list, modifier = detailModifier, contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(28.dp)) {
        item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val height = (maxWidth * .76f).coerceIn(265.dp, 460.dp)
                if (active) TrailerPreview(previewTrailer, title.image(true), previewVisible && !moving && castID == null,
                    height = height, showAudioControl = true, fallbackUrl = officialTrailer ?: previewTrailer,
                    autoplayDelayMillis = 3_000L)
                else RemoteImage(title.image(true), null, Modifier.fillMaxWidth().height(height))
                if (titleInHero) {
                    Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(height * .55f)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .88f)))))
                    Text(title.title, Modifier.align(Alignment.BottomStart)
                        .padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
                        .semantics { heading() },
                        style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = Color.White)
                }
                IconButton(onClick = hapticClick(close), modifier = Modifier.align(Alignment.TopStart).padding(10.dp).size(44.dp)) {
                    Box(Modifier.size(32.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.ChevronLeft, "Close details", Modifier.size(20.dp), tint = Color.White)
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!titleInHero) Text(title.title, Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Text(listOf(if (title.rating > 0) "★ %.1f".format(title.rating) else "", releaseNotice ?: title.year, details?.runtime.orEmpty())
                    .filter { it.isNotBlank() }.joinToString(" · "), color = Muted)
                details?.genres?.takeIf { it.isNotEmpty() }?.let { genres ->
                    Text(genres, style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
                }
                if (title.overview.isNotBlank()) {
                    Text(title.overview, style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (overviewExpanded || !titleInHero) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!overviewExpanded) overviewClipped = it.hasVisualOverflow })
                    if (overviewClipped || overviewExpanded) {
                        TextButton(onClick = { overviewExpanded = !overviewExpanded }, contentPadding = PaddingValues(0.dp)) {
                            Text(if (overviewExpanded) "Read less" else "Read more")
                        }
                    }
                }
                val playPreferred = canPlay && episodeReleaseNotice(preferredSeason, preferredEpisode) == null
                val saveAction: @Composable (Modifier) -> Unit = { modifier ->
                    SecondaryButton(onClick = { vm.toggleSaved(title) }, modifier = modifier.heightIn(min = 50.dp)) {
                        Icon(if (saved) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (saved) "Saved" else "Add to List")
                    }
                }
                if (playPreferred) {
                    val watchAction: @Composable (Modifier) -> Unit = { modifier ->
                        Button(onClick = hapticClick { play(preferredEpisode, preferredSeason) },
                            modifier = modifier.heightIn(min = 50.dp), shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.onSurface,
                                contentColor = MaterialTheme.colorScheme.surface)) {
                            Icon(Icons.Rounded.PlayArrow, null)
                            Spacer(Modifier.width(8.dp))
                            Text(when {
                                previous == null || media.type == MediaType.MOVIE -> "Play"
                                media.type == MediaType.ANIME -> "Watch episode ${previous.episode}"
                                else -> "Watch S${previous.season} E${previous.episode}"
                            })
                        }
                    }
                    val downloadAction: @Composable (Modifier) -> Unit = { modifier ->
                        Box(modifier) {
                            if (media.type == MediaType.MOVIE) com.streamify.app.downloads.DownloadButton(title)
                            else com.streamify.app.downloads.DownloadButton(title, preferredSeason, preferredEpisode)
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if (maxWidth >= (400 * fontScale.coerceAtLeast(1f)).dp) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                watchAction(Modifier.weight(1f))
                                saveAction(Modifier.weight(1f))
                                downloadAction(Modifier.weight(1f))
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                watchAction(Modifier.fillMaxWidth())
                                saveAction(Modifier.fillMaxWidth())
                                downloadAction(Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (media.type == MediaType.ANIME) AnimeWatchChoices(vm.store) { play(preferredEpisode, preferredSeason) }
                } else saveAction(Modifier.fillMaxWidth())
                details?.trailer?.takeIf { officialTrailer == null }?.let { url ->
                    TextButton(onClick = hapticClick { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                        contentPadding = PaddingValues(horizontal = 0.dp)) {
                        Icon(Icons.Rounded.SmartDisplay, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp)); Text("Trailer")
                    }
                }
            }
        }
        if (state.loading) item { Loading() }
        state.error?.let { item { ErrorBanner(it) { retry++ } } }
        if (media.type != MediaType.MOVIE && canPlay) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("Episodes", modifier = Modifier.padding(horizontal = 20.dp))
                Box(Modifier.padding(horizontal = 20.dp)) {
                    var choosing by remember { mutableStateOf(false) }
                    SecondaryButton(onClick = { choosing = true }) { Text(if (media.type == MediaType.ANIME) "Episodes" else "Season $season");Spacer(Modifier.width(12.dp));Icon(Icons.Rounded.ExpandMore,null) }
                    DropdownMenu(choosing, { choosing = false }) {
                        details?.seasons.orEmpty().forEach { choice -> DropdownMenuItem(text = { Text(choice.name) }, onClick = hapticClick { season=choice.number;choosing=false }) }
                    }
                }
                }
            }
            if (episodes.loading) item { Loading() }
            episodes.error?.let { item { ErrorBanner(it) { episodeRetry++ } } }
            if (!episodes.loading && episodes.error == null && episodes.data?.isEmpty() == true) item { Message("No episodes yet", "Episodes for this season will appear when available.") }
            items(episodes.data.orEmpty(), key = { "episode-${season}-${it.number}" }) { episode ->
                val episodeRelease = upcomingDateLabel(episode.date)
                val episodeAction = if (episodeRelease == null) Modifier.clickable(onClick = hapticClick { play(episode.number) }) else Modifier
                Column(Modifier.padding(horizontal = 20.dp).fillMaxWidth().then(episodeAction), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.width(128.dp).height(76.dp).clip(RoundedCornerShape(8.dp))) {
                            RemoteImage(if (media.type == MediaType.ANIME) title.image(true) else episode.still.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w342$it" }, null, Modifier.fillMaxSize())
                            if (episodeRelease == null) Surface(Modifier.align(Alignment.Center).size(34.dp), shape = androidx.compose.foundation.shape.CircleShape, color = Color.Black.copy(alpha=.6f), border = androidx.compose.foundation.BorderStroke(1.dp, Color.White)) {
                                Box(contentAlignment=Alignment.Center) { Icon(Icons.Rounded.PlayArrow,"Watch episode ${episode.number}",tint=Color.White) }
                            }
                            if(previous?.season==season && previous.episode==episode.number && previous.durationSeconds>0) {
                                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha=.3f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(previous.progress).background(StreamRed)) }
                            }
                        }
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Text("${episode.number}. ${episode.title}",style=MaterialTheme.typography.titleSmall,maxLines=3,overflow=TextOverflow.Ellipsis)
                            Text(episodeRelease ?: if(episode.runtime>0) "${episode.runtime} min" else episode.date,color=Muted,style=MaterialTheme.typography.labelMedium)
                        }
                        if (episodeRelease == null) com.streamify.app.downloads.DownloadButton(title, season, episode.number, compact = true, episodeTitle = episode.title, thumbnail = episode.still.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w342$it" })
                    }
                    if (media.type != MediaType.ANIME || episode.overview.isNotBlank()) Text(episode.overview.ifBlank { "Episode synopsis unavailable." }, maxLines=4,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium,color=Muted)
                }
            }
        }
        if (details?.cast?.isNotEmpty() == true) item {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Cast", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(details.cast) { credit -> Column(Modifier.width(104.dp).clickable(enabled = credit.id > 0, onClick = hapticClick { castID = credit.id })) {
                        RemoteImage(credit.image.takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w185$it" }, null, Modifier.width(104.dp).height(136.dp).clip(RoundedCornerShape(12.dp)))
                        Text(credit.name, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(credit.character, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } }
                }
            }
        }
        item { MediaShelf("More like this", details?.related.orEmpty()) { vm.selected = it } }
    }
}
}
