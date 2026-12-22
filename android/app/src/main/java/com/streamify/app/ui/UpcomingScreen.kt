package com.streamify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.streamify.app.LoadState
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.LocalDate

/** Opt-in future releases; this feed is never used to populate normal shelves. */
@Composable
fun UpcomingScreen(vm: StreamifyViewModel) {
    var scope by rememberSaveable { mutableStateOf("All") }
    val grid = rememberLazyGridState()
    RootTabScrollToTop(vm) { grid.animateScrollToItem(0) }
    val today = LocalDate.now()
    val key = "upcoming:popular:$today:${vm.catalogRevision}"
    var pages by remember(key) { mutableStateOf(listOf(MediaType.MOVIE, MediaType.TV).mapNotNull { type ->
        vm.discoveryCache["$key:${type.name}"]?.data?.let { type to it }
    }.toMap()) }
    var loading by remember(key, scope) { mutableStateOf(false) }
    var error by remember(key, scope) { mutableStateOf<String?>(null) }
    var requested by remember(key) { mutableIntStateOf(0) }
    var handledRequest by remember(key) { mutableIntStateOf(0) }
    var autoBlocked by remember(key, scope) { mutableStateOf(false) }
    val allItems = upcomingCatalogItems(listOf(MediaType.MOVIE, MediaType.TV).map { pages[it]?.items.orEmpty() }, today)
    val items = allItems.filter { scope == "All" || (scope == "Movies" && it.type == MediaType.MOVIE) || (scope == "Shows" && it.type == MediaType.TV) }
    val types = when (scope) { "Movies" -> listOf(MediaType.MOVIE); "Shows" -> listOf(MediaType.TV); else -> listOf(MediaType.MOVIE, MediaType.TV) }
    val hasMore = types.any { pages[it]?.let { page -> page.page < page.pages } != false }
    val nearEnd by remember { derivedStateOf {
        (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - 5
    } }
    LaunchedEffect(scope) { grid.scrollToItem(0) }
    LaunchedEffect(key, scope, requested, nearEnd, pages.mapValues { it.value.page }) {
        val initial = types.any { it !in pages }
        val autoMore = nearEnd && items.isNotEmpty() && !autoBlocked
        if ((!initial && !autoMore && requested <= handledRequest) || loading || error != null || !hasMore || vm.store.tmdbKey.isBlank()) return@LaunchedEffect
        loading = true
        handledRequest = requested
        try {
            val next = coroutineScope {
                types.filter { type -> pages[type]?.let { it.page < it.pages } != false }.map { type -> async {
                    val previous = pages[type]
                    val result = vm.repository.catalog("discover/${type.path}", type, page = (previous?.page ?: 0) + 1, visibility = CatalogVisibility.UPCOMING)
                    type to result.copy(items = (previous?.items.orEmpty() + result.items).distinctBy { it.key })
                } }.awaitAll()
            }
            autoBlocked = next.none { (type, result) ->
                val existing = pages[type]?.items.orEmpty().map { it.key }.toSet()
                result.items.any { it.key !in existing }
            }
            pages = pages + next
            next.forEach { (type, result) -> vm.discoveryCache["$key:${type.name}"] = LoadState(result) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "Unable to load upcoming titles." }
        finally { loading = false }
    }
    LazyVerticalGrid(catalogGridCells(), state = grid, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = rootContentBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = hapticClick { vm.tab = "Home" }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to home") }
                    Text("Upcoming", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                }
                Text("Movies and shows coming soon. Release dates can change.", color = Muted)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf("All", "Movies", "Shows")) { label -> FilterPill(label, scope == label, { scope = label }) }
                }
            }
        }
        if (vm.store.tmdbKey.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) { Message("Connect your catalog", "Add your TMDB key in Settings to browse upcoming movies and shows.") }
        items(items, key = { it.key }) { media ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MediaPoster(media, { vm.selected = media }, roomy = true)
                Text(media.releaseLabel(today), color = Muted, style = MaterialTheme.typography.labelSmall)
            }
        }
        if (loading) item(span = { GridItemSpan(maxLineSpan) }) { Loading() }
        error?.let { message -> item(span = { GridItemSpan(maxLineSpan) }) { ErrorBanner(message) { error = null; requested++ } } }
        if (!loading && error == null && items.isEmpty() && vm.store.tmdbKey.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) { Message("No upcoming titles here yet", "Check another media type or load the next page.") }
        if (hasMore && !loading && error == null && vm.store.tmdbKey.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
            SecondaryButton(onClick = { requested++ }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Load more") }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Text("Film and series data by TMDB", color = Muted, style = MaterialTheme.typography.labelSmall) }
    }
}
