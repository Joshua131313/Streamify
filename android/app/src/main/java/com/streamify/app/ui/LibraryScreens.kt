package com.streamify.app.ui

import androidx.compose.foundation.combinedClickable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.streamify.app.*
import com.streamify.app.data.*
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

@Composable
fun BrowseScreen(vm: StreamifyViewModel) {
    val rootScroll = key(vm.providerBrowseEntry) { rememberLazyGridState() }
    RootTabScrollToTop(vm) { rootScroll.animateScrollToItem(0) }
    var searchOrigin by remember { mutableStateOf(Rect.Zero) }
    LaunchedEffect(Unit) { if (vm.catalog.data == null && !vm.catalog.loading && vm.catalog.error == null) vm.loadCatalog() }
    val genres by produceState<List<Genre>>(emptyList(), vm.browseType) {
        try { value = vm.repository.genres(vm.browseType) } catch (_: Exception) { coroutineContext.ensureActive() }
    }
    val state = vm.catalog
    if (vm.catalogSearchOpen) CatalogSearchDialog(vm, searchOrigin, genres) { vm.catalogSearchOpen = false }
    LazyVerticalGrid(catalogGridCells(), modifier = if (vm.catalogSearchOpen) Modifier.clearAndSetSemantics { } else Modifier, state = rootScroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = rootContentBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Surface(onClick = hapticClick { vm.catalogSearchOpen = true }, modifier = Modifier.fillMaxWidth().onGloballyPositioned { searchOrigin = it.boundsInWindow() },
                shape = RoundedCornerShape(16.dp), color = Panel) {
                Row(Modifier.padding(horizontal = 16.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Rounded.Search, null, tint = Muted)
                    Text(vm.query.ifBlank { "Search movies, series & anime" }, Modifier.weight(1f), color = Muted, maxLines = 1)
                    Icon(Icons.Rounded.OpenInFull, null, Modifier.size(16.dp), tint = Muted)
                }
            }
        }
        if (vm.query.isBlank()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionLabel("Find your next favorite")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { FilterPill("All", vm.browseAll, vm::browseAllMedia) }
                        item { FilterPill("Movies", !vm.browseAll && vm.browseType == MediaType.MOVIE, { vm.browse(MediaType.MOVIE) }) }
                        item { FilterPill("Series", !vm.browseAll && vm.browseType == MediaType.TV, { vm.browse(MediaType.TV) }) }
                        item { FilterPill("Anime", !vm.browseAll && vm.browseType == MediaType.ANIME, { vm.browse(MediaType.ANIME) }) }
                        item { FilterPill("Collections", false, { vm.navigate(Destination.Collections) }) }
                    }
                    if (!vm.browseAll && vm.browseType != MediaType.ANIME) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Choice("Genre", listOf(0 to "All genres") + genres.map { it.id to it.name }, vm.browseGenre) { vm.filterCatalog(genre = it) } }
                        item { Choice("Provider", listOf(0 to "All providers") + catalogProviders.map { it.id to it.name }, vm.browseProvider) { vm.filterCatalog(provider = it) } }
                    }
                }
            }
            if (vm.searches.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Recent searches", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Muted)
                        SecondaryButton(onClick = vm::clearSearches) { Text("Clear") }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(vm.searches) { term -> FilterPill(term, false, { vm.search(term); vm.catalogSearchOpen = true }, leading = { Icon(Icons.Rounded.History, null, Modifier.size(16.dp)) }) }
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            if (vm.query.isBlank() && !vm.browseAll) LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item { FilterPill("Popular", vm.browseSort == "popular", { vm.browse(sort = "popular") }) }
                item { FilterPill("Top rated", vm.browseSort == "top_rated", { vm.browse(sort = "top_rated") }) }
            } else if (vm.query.isNotBlank()) SectionLabel("Search results", "Titles matching “${vm.query}”")
        }
        state.error?.let { item(span = { GridItemSpan(maxLineSpan) }) { ErrorBanner(it) { vm.loadCatalog() } } }
        items(state.data?.items.orEmpty(), key = { it.key }) { media -> MediaPoster(media, { vm.rememberSearch(); vm.selected = media }, roomy = true) }
        if (state.loading) item(span = { GridItemSpan(maxLineSpan) }) { Loading() }
        if (!state.loading && state.error == null && state.data?.items?.isEmpty() == true) item(span = { GridItemSpan(maxLineSpan) }) {
            Message("No matches", "Try a different title or change your filters.")
        }
        if (!state.loading && (state.data?.page ?: 1) < (state.data?.pages ?: 1)) item(span = { GridItemSpan(maxLineSpan) }) {
            SecondaryButton(onClick = { vm.loadCatalog(more = true) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Load more") }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(vm: StreamifyViewModel) {
    val rootScroll = rememberLazyGridState()
    RootTabScrollToTop(vm) { rootScroll.animateScrollToItem(0) }
    var actionEntry by remember {mutableStateOf<com.streamify.app.data.History?>(null)}
    var actionSource by remember { mutableStateOf<MediaCardSource?>(null) }
    val haptics=androidx.compose.ui.platform.LocalHapticFeedback.current
    actionEntry?.let {entry -> MediaActionsSheet(entry.media,{actionEntry=null},{actionSource?.open { vm.selected=entry.media } ?: run { vm.selected=entry.media }},entry.season,entry.episode,{vm.removeHistory(entry.media)})}
    val context = androidx.compose.ui.platform.LocalContext.current
    var history by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableIntStateOf(-1) }
    var confirmClear by remember { mutableStateOf(false) }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear watch history?") },
        text = { Text("This removes the watch history for this profile.") },
        confirmButton = { TextButton(onClick = hapticClick { vm.clearWatchHistory(); confirmClear = false }) { Text("Clear history") } },
        dismissButton = { TextButton(onClick = hapticClick { confirmClear = false }) { Text("Cancel") } })
    fun matches(media: Media) = (query.isNotBlank() || media.releasedForBrowsing()) && media.title.contains(query.trim(), true) && (type < 0 || media.type.ordinal == type)
    val saved = vm.saved.filter(::matches)
    val watched = vm.history.filter { matches(it.media) }
    val empty = if (history) vm.history.isEmpty() else vm.saved.isEmpty()
    LazyVerticalGrid(catalogGridCells(), state = rootScroll, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = rootContentBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SectionLabel("Made for your downtime", "Your saved favorites and everything you’ve started.")
                SecondaryButton(onClick = { com.streamify.app.downloads.openDownloads(context) }) {
                    Icon(Icons.Rounded.Download, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("View downloads")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (vm.account.uid == null) Icons.Rounded.PhoneAndroid else Icons.Rounded.CloudDone, null, Modifier.size(16.dp), tint = Muted)
                    Text(if (vm.account.uid == null) "Guest library · on this device" else if (vm.account.pendingWrites) "Waiting to sync" else if (vm.account.offline) "Offline · cached library" else "Synced with your web account", color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { FilterPill("Saved · ${vm.saved.size}", !history, { history = false }) }
                    item { FilterPill("History · ${vm.history.size}", history, { history = true }) }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PageSearchField(query, { query = it }, if (history) "Find in history" else "Find in your list")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Choice("Media type", listOf(-1 to "All titles", 0 to "Movies", 1 to "Series", 2 to "Anime"), type) { type = it }
                    if (history && vm.history.isNotEmpty()) SecondaryButton(onClick = { confirmClear = true }) { Text("Clear history", color = StreamRed) }
                }
            }
        }
        if (empty) item(span = { GridItemSpan(maxLineSpan) }) {
            PagePanel {
                Message(if (history) "Start something great" else "Keep the good ones",
                    if (history) "Titles you open in the player will appear here." else "Save a movie or series and find it here whenever you’re ready.",
                    "Explore titles", { vm.tab = "Browse" })
            }
        } else if ((history && watched.isEmpty()) || (!history && saved.isEmpty())) item(span = { GridItemSpan(maxLineSpan) }) {
            Message("No titles match", "Try another name or media type.", "Clear filters", { query = ""; type = -1 })
        }
        if (history) items(watched, key = { it.media.key }, span = { GridItemSpan(maxLineSpan) }) { item ->
            val source = rememberMediaCardSource(item.media, cornerDp = 10f)
            WatchHistoryRow(item, details = { source.open { vm.selected = item.media } }, resume = {
                val provider = if (item.media.type == MediaType.ANIME) vm.store.animeServerId else vm.store.serverId
                context.startActivity(PlayerActivity.mediaIntent(context, item.media, item.season, item.episode, provider))
            }, actions = {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                actionSource = source; actionEntry = item
            }, source = source)
        } else items(saved, key = { it.key }) { media -> MediaPoster(media, { vm.selected = media }, roomy = true) }
    }
}
